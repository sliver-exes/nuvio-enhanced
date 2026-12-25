package com.nuvio.app.features.downloads

import android.os.Process
import android.util.Log
import com.nuvio.app.features.p2p.TorrentDownloadEngine
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

internal val downloadHttpClient = OkHttpClient.Builder()
    .dns(com.nuvio.app.core.network.NuvioDns)
    .connectTimeout(60, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    // Over HTTP/2 every download from one host shares a single TCP connection, so a second download
    // (or a segment) just splits the first one's speed. HTTP/1.1 gives each its own connection.
    .protocols(listOf(Protocol.HTTP_1_1))
    .build()

/** Download threads run at background priority so the player's CPU and I/O come first. */
private val downloadDispatcher = Executors.newCachedThreadPool { runnable ->
    Thread {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        runnable.run()
    }.apply { name = "download-io"; isDaemon = true }
}.asCoroutineDispatcher()

internal class DownloadHttpException(val statusCode: Int) : IOException("Download failed: HTTP $statusCode")

/** The source answered with a web page or API reply instead of media; retrying the same link won't help. */
internal class DownloadNotMediaException : IOException(DOWNLOAD_NOT_MEDIA_MESSAGE)

/** The file on disk is not the size the server announced, so it can't be the whole video. */
internal class DownloadIncompleteException(expected: Long, actual: Long) :
    IOException("Download is incomplete: $actual of $expected bytes on disk")

/**
 * Fails unless the file holds exactly [expectedTotal] bytes. A short or long file would play with gaps or
 * garbage, so it is never completed; the retry then resumes a short file or restarts a long one.
 * A null total (the server never said) cannot be checked.
 */
internal fun verifyDownloadedSize(sink: DownloadSink, expectedTotal: Long?) {
    if (expectedTotal == null || expectedTotal <= 0L) return
    val actual = sink.length()
    if (actual != expectedTotal) throw DownloadIncompleteException(expectedTotal, actual)
}

private const val TAG = "NuvioDownloadTransfer"

private fun logResume(message: String) {
    // Plain JVM tests have no Android log.
    runCatching { Log.i(TAG, message) }
}

/** Fails when the start of what was written is a web page, so it is never completed as the video. */
internal fun verifyNotWebPage(sink: DownloadSink) {
    val length = sink.length()
    if (length <= 0L) return
    val head = sink.readAt(0L, minOf(length, NON_MEDIA_SNIFF_BYTES.toLong()).toInt())
    if (looksLikeNonMediaResponse(null, head)) throw DownloadNotMediaException()
}

internal suspend fun transferAndroidDownload(
    item: DownloadItem,
    sink: DownloadSink,
    validator: String?,
    client: OkHttpClient = downloadHttpClient,
    /** Highest byte of the file known to be contiguous; null when the file length can be trusted. */
    safeOffset: Long? = null,
    onSafeOffset: (Long?) -> Unit = {},
    /** Progress of each segment of a stopped segmented run; lets a resume continue them in place. */
    segmentState: SegmentState? = null,
    onSegmentState: (SegmentState?) -> Unit = {},
    segmentedMinTotalBytes: Long = SEGMENTED_MIN_TOTAL_BYTES,
    minSegmentBytes: Long = MIN_SEGMENT_BYTES,
    /** Called once a partial file adopted from another source has been checked against this one. */
    onResumeVerified: () -> Unit = {},
    log: (String) -> Unit = ::logResume,
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Unit = coroutineScope {
    val activeCall = AtomicReference<Call?>()
    val transfer = async(downloadDispatcher) {
        try {
            require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
            var offset = sink.length()
            // Segments of the same source are continued in place; an adopted file never is, because
            // only its head and tail are checked against the new source.
            var resumeState = segmentState?.takeIf { item.resumeFromFileName == null && it.isResumable(item.totalBytes, offset) }
            if (resumeState != null) {
                offset = resumeState.prefix
            } else {
                val safe = safeOffset ?: segmentState?.prefix
                if (safe != null && safe < offset) {
                    // A segmented run was cut off; only the contiguous part of the file is real.
                    offset = safe
                    sink.truncate(offset)
                }
                if (segmentState != null) onSegmentState(null)
            }
            var segmentsTried = resumeState != null
            var ignoreValidator = false
            if (offset > 0L && item.resumeFromFileName != null) {
                // The partial file came from another source: continue it only if this one serves the same bytes.
                val verdict = verifyResumeOverlap(
                    localLength = offset,
                    expectedTotal = item.totalBytes,
                    readLocal = sink::readAt,
                    fetchRemote = { start, end -> fetchRangeProbe(client, item, start, end, activeCall) },
                )
                ensureActive()
                if (verdict !is ResumeVerdict.Resume) {
                    offset = 0L
                    sink.truncate(0L)
                }
                onResumeVerified()
            }

            while (true) {
                ensureActive()
                val request = Request.Builder().url(item.sourceUrl).apply {
                    item.sourceHeaders.forEach { (key, value) ->
                        if (!key.equals("Range", true) && !key.equals("If-Range", true) &&
                            !key.equals("Accept-Encoding", true)) header(key, value)
                    }
                    header("Accept-Encoding", "identity")
                    if (offset > 0L) {
                        header("Range", "bytes=$offset-")
                        if (!ignoreValidator) validator?.let { header("If-Range", it) }
                    }
                }.build()
                val call = client.newCall(request)
                activeCall.set(call)
                ensureActive()
                var segmentPlan: List<DownloadSegment>? = null
                var segmentDone: List<Long>? = null
                var stateMismatch = false
                var segmentTotal = 0L
                var segmentValidator: String? = validator
                var restartFromZero = false
                var validatorDrifted = false
                var alreadyComplete = false
                call.execute().use { response ->
                    val outcome = classifyRangeResponse(
                        requestedOffset = offset,
                        statusCode = response.code,
                        contentRange = response.header("Content-Range"),
                        knownTotal = item.totalBytes,
                    )
                    val responseValidator = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                        ?: response.header("Last-Modified")
                    log(
                        "${item.fileName}: requested offset=$offset, got HTTP ${response.code}, " +
                            "Content-Range=${response.header("Content-Range")}, " +
                            "Content-Length=${response.header("Content-Length")}, outcome=$outcome",
                    )
                    // A server that ignores Range sends the whole file again: keep the partial file and
                    // skip the bytes already on disk instead of starting over.
                    val catchUp = if (outcome is RangeOutcome.Restart && response.code == 200 && resumeState == null) {
                        planNoRangeCatchUp(
                            offset = offset,
                            contentLength = response.body?.contentLength()?.takeIf { it >= 0L },
                            knownTotal = item.totalBytes,
                            previousValidator = validator,
                            responseValidator = responseValidator,
                        ) as? NoRangePlan.CatchUp
                    } else null
                    when {
                        catchUp != null -> Unit
                        outcome == RangeOutcome.Failed -> throw DownloadHttpException(response.code)
                        outcome == RangeOutcome.AlreadyComplete -> {
                            alreadyComplete = true
                            return@use
                        }
                        // A 200 to a conditional range request may only mean the validator changed
                        // (CDNs hand out different ETags); the overlap check below can still resume it.
                        outcome is RangeOutcome.Restart && response.code == 200 && validator != null &&
                            !ignoreValidator && item.totalBytes != null -> {
                            validatorDrifted = true
                            return@use
                        }
                        // The 200 body is the whole file, so it is streamed in place of the partial one.
                        outcome is RangeOutcome.Restart && response.code != 200 -> {
                            restartFromZero = true
                            return@use
                        }
                    }
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
                    val resumed = outcome == RangeOutcome.Resume
                    // The body of a range reply from mid-file has no header to sniff, so only a reply
                    // that starts at byte 0 gets its first chunk checked, once it has been read below
                    // (peeking would block on a slow body); the type alone is checked up front.
                    val startsAtZero = (!resumed && catchUp == null) || offset == 0L
                    val contentType = response.header("Content-Type")
                    val typeIsPage = if (startsAtZero) looksLikePageContentType(contentType) else looksLikeNonMediaResponse(contentType, null)
                    if (typeIsPage) throw DownloadNotMediaException()
                    val startingBytes = if (resumed || catchUp != null) offset else 0L
                    val body = response.body ?: throw IOException("Download response is empty")
                    val contentLength = body.contentLength().takeIf { it >= 0L }
                    // A catch-up body is the whole file, so its length is the total on its own.
                    val totalBytes = range?.second ?: contentLength?.let { (if (resumed) startingBytes else 0L) + it }
                    onHeaders(totalBytes, responseValidator)
                    val kept = resumeState
                    if (kept != null) {
                        if (resumed && totalBytes == kept.total && (responseValidator ?: validator) == kept.validator) {
                            segmentPlan = kept.segments
                            segmentDone = kept.done
                            segmentTotal = kept.total
                            segmentValidator = responseValidator ?: validator
                        } else {
                            stateMismatch = true
                        }
                        return@use
                    }
                    if (catchUp == null && !segmentsTried && totalBytes != null && totalBytes >= segmentedMinTotalBytes &&
                        (resumed || response.header("Accept-Ranges").equals("bytes", ignoreCase = true))) {
                        segmentsTried = true
                        val plan = planDownloadSegments(
                            startingBytes,
                            totalBytes,
                            minSegmentBytes = minSegmentBytes,
                            maxParts = if (item.torrent != null) {
                                torrentSegmentCount(TorrentDownloadEngine.activeTorrents)
                            } else {
                                SEGMENT_COUNT
                            },
                        )
                        if (plan.isNotEmpty()) {
                            segmentPlan = plan
                            segmentTotal = totalBytes
                            segmentValidator = responseValidator ?: validator
                            return@use
                        }
                    }
                    onSafeOffset(null)
                    var downloaded = startingBytes
                    onProgress(downloaded, totalBytes)
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        if (catchUp != null) {
                            val tailLength = catchUpTailLength(offset)
                            val verifier = CatchUpVerifier(offset, sink.readAt(offset - tailLength, tailLength))
                            while (!verifier.isDone) {
                                ensureActive()
                                val read = input.read(buffer, 0, verifier.nextChunk(buffer.size))
                                if (read < 0) throw IOException("Download ended before all bytes were received")
                                verifier.accept(buffer, read)
                            }
                            if (!verifier.matches) {
                                restartFromZero = true
                                return@use
                            }
                        }
                        ensureActive()
                        var size = input.read(buffer)
                        // The first chunk is checked before anything is written, so a page never reaches the file.
                        if (startsAtZero && size > 0 &&
                            looksLikeNonMediaResponse(contentType, buffer.copyOf(minOf(size, NON_MEDIA_SNIFF_BYTES)))) {
                            throw DownloadNotMediaException()
                        }
                        sink.open(append = startingBytes > 0L).use { output ->
                            while (size != -1) {
                                output.write(buffer, 0, size)
                                downloaded += size
                                onProgress(downloaded, totalBytes)
                                ensureActive()
                                size = input.read(buffer)
                            }
                            output.fd.sync()
                        }
                    }
                    if (restartFromZero) return@use
                    ensureActive()
                    if (totalBytes != null && downloaded != totalBytes) {
                        throw IOException("Download ended before all bytes were received")
                    }
                    return@async
                }
                if (stateMismatch) {
                    // The source no longer matches the saved segments: keep only what is contiguous.
                    resumeState = null
                    segmentsTried = false
                    sink.truncate(offset)
                    onSegmentState(null)
                    onSafeOffset(null)
                    continue
                }
                if (alreadyComplete) {
                    onSegmentState(null)
                    onProgress(offset, offset)
                    return@async
                }
                if (validatorDrifted) {
                    val verdict = verifyResumeOverlap(
                        localLength = offset,
                        expectedTotal = item.totalBytes,
                        readLocal = sink::readAt,
                        fetchRemote = { start, end -> fetchRangeProbe(client, item, start, end, activeCall) },
                    )
                    ensureActive()
                    if (verdict is ResumeVerdict.Resume) {
                        ignoreValidator = true
                        if (resumeState != null) {
                            // Only the prefix was compared with this source, so nothing past it can be kept.
                            resumeState = null
                            segmentsTried = false
                            sink.truncate(offset)
                            onSegmentState(null)
                            onSafeOffset(null)
                        }
                    } else restartFromZero = true
                    if (!restartFromZero) continue
                }
                if (restartFromZero) {
                    offset = 0L
                    sink.truncate(0L)
                    resumeState = null
                    segmentsTried = false
                    onSegmentState(null)
                    onSafeOffset(null)
                    continue
                }
                val plan = segmentPlan ?: continue
                // A failed segmented run falls back to one connection; the saved state is spent either way.
                resumeState = null
                segmentsTried = true
                val start = plan.first().start
                if (start == 0L && segmentDone == null) sink.truncate(0L)
                val outcome = downloadSegments(
                    item = item, sink = sink, client = client, validator = segmentValidator,
                    segments = plan, from = start, total = segmentTotal,
                    onProgress = onProgress, onSafeOffset = onSafeOffset,
                    onSegmentState = onSegmentState, initialDone = segmentDone,
                )
                if (outcome.error == null) return@async
                // One connection takes over from the contiguous part that is on disk.
                offset = outcome.prefix
            }
        } catch (error: Exception) {
            // Closing a cancelled HTTP call throws IOException from its blocking read.
            ensureActive()
            throw error
        }
    }
    try {
        transfer.await()
    } finally {
        activeCall.get()?.cancel()
    }
}

/** Fetches a small byte range, for comparing a partial file with what a source serves. Null when it fails. */
private fun fetchRangeProbe(
    client: OkHttpClient,
    item: DownloadItem,
    start: Long,
    endInclusive: Long,
    activeCall: AtomicReference<Call?>,
): RangeProbe? = try {
    val request = Request.Builder().url(item.sourceUrl).apply {
        item.sourceHeaders.forEach { (key, value) ->
            if (!key.equals("Range", true) && !key.equals("If-Range", true) &&
                !key.equals("Accept-Encoding", true)) header(key, value)
        }
        header("Accept-Encoding", "identity")
        header("Range", "bytes=$start-$endInclusive")
    }.build()
    val call = client.newCall(request)
    activeCall.set(call)
    call.execute().use { response ->
        val wanted = (endInclusive - start + 1).toInt()
        val bytes = if (response.code == 206) {
            val input = response.body?.byteStream()
            val buffer = ByteArray(wanted)
            var read = 0
            while (input != null && read < wanted) {
                val size = input.read(buffer, read, wanted - read)
                if (size < 0) break
                read += size
            }
            buffer.copyOf(read)
        } else ByteArray(0)
        RangeProbe(response.code, response.header("Content-Range"), bytes)
    }
} catch (_: IOException) {
    null
}

internal fun parseDownloadContentRange(value: String): Pair<Long, Long?>? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull()
    if (end < start || (total != null && end >= total)) return null
    return start to total
}

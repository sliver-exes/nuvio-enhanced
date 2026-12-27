package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveVideoPlan
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.SinkArchiveOutput
import com.nuvio.app.features.archive.singleVideoEntry
import com.nuvio.app.features.archive.Crc32
import com.nuvio.app.features.archive.HttpRangeSource
import com.nuvio.app.features.archive.RawSegment
import com.nuvio.app.features.archive.contiguousRawPrefix
import com.nuvio.app.features.archive.peekVideoPlan
import com.nuvio.app.features.archive.planEntrySegments
import com.nuvio.app.features.archive.zip.EntryDecoder
import com.nuvio.app.features.archive.zip.ZIP_METHOD_DEFLATE
import com.nuvio.app.features.archive.zip.ZIP_METHOD_STORED
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.archive.zip.archiveEnd
import com.nuvio.app.features.archive.zip.archiveRangeForRaw
import com.nuvio.app.features.archive.zip.planEntryResume
import com.nuvio.app.features.archive.zip.resumePointFor
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** The link served a zip where a video was expected; the scheduler peeks inside before deciding what to save. */
internal class DownloadArchiveBodyException : IOException("The link serves a zip archive")

/** The unpacked video does not match the CRC-32 the archive records for it. Not retried. */
internal class ArchiveCrcException : Exception("The downloaded video did not match the archive's checksum.")

/**
 * Peeks into the zip at the item's URL through a few Range requests. A plan comes back only for a zip of
 * exactly one readable video; anything else (not a zip, several videos, no Range support) returns null and
 * the file downloads as it is.
 */
internal fun peekArchiveVideo(item: DownloadItem, client: OkHttpClient): ArchiveVideoPlan? {
    val source = HttpRangeSource.open(client, item.sourceUrl, item.sourceHeaders) ?: return null
    return try {
        peekVideoPlan(source)
    } finally {
        source.close()
    }
}

private fun archiveRequest(item: DownloadItem, validator: String?, start: Long, endInclusive: Long): Request =
    Request.Builder().url(item.sourceUrl).apply {
        item.sourceHeaders.forEach { (key, value) ->
            if (!key.equals("Range", true) && !key.equals("If-Range", true) && !key.equals("Accept-Encoding", true)) {
                header(key, value)
            }
        }
        header("Accept-Encoding", "identity")
        header("Range", "bytes=$start-$endInclusive")
        validator?.let { header("If-Range", it) }
    }.build()

private fun requireRange(response: okhttp3.Response, start: Long) {
    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
    if (response.code != 206 || range == null || range.first != start) {
        if (response.code in 400..499 && response.code != 429) throw DownloadHttpException(response.code)
        throw IOException("Server did not honour the range request (HTTP ${response.code})")
    }
}

/**
 * Downloads one video out of a zip into [sink]: the compressed bytes are decoded as they arrive and only the
 * video is written, so the archive never occupies disk. The sink's length is the resume point:
 * - stored and stored-block entries restart at the block boundary at or below it, by arithmetic;
 * - a really compressed entry restarts its stream and skips what the sink already holds.
 * Big stored entries use parallel connections, like ordinary downloads. At the end the CRC-32 is checked
 * (inline for one pass, by reading the file back otherwise) and a mismatch empties the sink.
 */
internal suspend fun transferArchiveEntry(
    item: DownloadItem,
    plan: ArchiveVideoPlan,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    safeOffset: Long?,
    onSafeOffset: (Long?) -> Unit,
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    segmentedMinTotalBytes: Long = SEGMENTED_MIN_TOTAL_BYTES,
    minSegmentBytes: Long = MIN_SEGMENT_BYTES,
): Unit = coroutineScope {
    if (plan.format != ArchiveFormat.Zip) {
        transferRegistryEntry(item, plan, sink, client, onSafeOffset, onHeaders, onProgress)
        return@coroutineScope
    }
    val calls = ConcurrentHashMap.newKeySet<Call>()
    val work = async(downloadDispatcher) {
        val mapping = plan.mapping
        val total = plan.videoSize
        var existing = sink.length().coerceAtMost(total)
        if (safeOffset != null && safeOffset < existing) existing = safeOffset
        val resume = planEntryResume(mapping, existing)
        if (sink.length() != resume.truncateTo) sink.truncate(resume.truncateTo)
        onHeaders(total, validator)
        onProgress(resume.truncateTo, total)
        val method = if (mapping is ZipEntryMapping.Plain) ZIP_METHOD_STORED else ZIP_METHOD_DEFLATE
        val randomAccess = mapping !is ZipEntryMapping.Compressed

        var inlineCrc: Long? = null
        val segments = if (randomAccess && total - resume.rawStart >= segmentedMinTotalBytes) {
            planEntrySegments(mapping, resume.rawStart, total, SEGMENT_COUNT, minSegmentBytes)
        } else {
            emptyList()
        }
        if (segments.isNotEmpty()) {
            fetchEntrySegments(item, mapping, method, sink, client, validator, segments, resume.rawStart, total, calls, onProgress, onSafeOffset)
        } else if (resume.rawStart < total || mapping is ZipEntryMapping.Compressed) {
            onSafeOffset(null)
            val crc = fetchEntrySequential(item, mapping, method, sink, client, validator, resume, total, calls, onProgress)
            // Only a pass that began at byte 0 of the video has seen every byte.
            if (resume.rawStart == 0L) inlineCrc = crc
        }
        val actual = inlineCrc ?: crcOfSink(sink, total)
        if (actual != plan.crc32) {
            sink.truncate(0L)
            onSafeOffset(null)
            throw ArchiveCrcException()
        }
        onProgress(total, total)
    }
    try {
        work.await()
    } finally {
        calls.forEach(Call::cancel)
    }
}

/** One connection: the rest of the entry from the resume point, decoded into the sink. Returns the pass's CRC. */
private suspend fun fetchEntrySequential(
    item: DownloadItem,
    mapping: ZipEntryMapping,
    method: Int,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    resume: com.nuvio.app.features.archive.zip.EntryResumePlan,
    total: Long,
    calls: MutableSet<Call>,
    onProgress: (Long, Long?) -> Unit,
): Long {
    val end = mapping.archiveEnd()
    var crc = 0L
    sink.open(append = resume.truncateTo > 0L).use { output ->
        val decoder = EntryDecoder(method, total, resume.skipOutput) { buffer, offset, count ->
            output.write(buffer, offset, count)
        }
        decoder.baseOutput = resume.rawStart
        try {
            if (resume.archiveStart < end) {
                val call = client.newCall(archiveRequest(item, validator, resume.archiveStart, end - 1))
                calls += call
                try {
                    call.execute().use { response ->
                        requireRange(response, resume.archiveStart)
                        val input = (response.body ?: throw IOException("Download response is empty")).byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var lastReported = -1L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            decoder.accept(buffer, 0, read)
                            val position = decoder.position
                            if (position != lastReported) {
                                lastReported = position
                                onProgress(maxOf(position, resume.truncateTo), total)
                            }
                        }
                    }
                } finally {
                    calls -= call
                }
            }
            if (decoder.position < total) {
                throw DownloadTruncatedException("Download ended before all bytes were received")
            }
            crc = decoder.finish()
        } finally {
            decoder.close()
        }
        output.fd.sync()
    }
    return crc
}

/** Parallel connections over block-aligned spans; each writes its own part of the sink in place. */
private suspend fun fetchEntrySegments(
    item: DownloadItem,
    mapping: ZipEntryMapping,
    method: Int,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    segments: List<RawSegment>,
    fromRaw: Long,
    total: Long,
    calls: MutableSet<Call>,
    onProgress: (Long, Long?) -> Unit,
    onSafeOffset: (Long?) -> Unit,
) {
    val done = AtomicLongArray(segments.size)
    fun snapshot() = LongArray(segments.size) { done.get(it) }
    onSafeOffset(fromRaw)
    try {
        coroutineScope {
            val reporter = launch {
                while (true) {
                    delay(1_000L)
                    val state = snapshot()
                    onProgress(fromRaw + state.sum(), total)
                    onSafeOffset(contiguousRawPrefix(segments, state, fromRaw))
                }
            }
            segments.mapIndexed { index, segment ->
                async(downloadDispatcher) {
                    try {
                        fetchEntrySegment(item, mapping, method, sink, client, validator, segment, done, index, calls)
                    } catch (error: Throwable) {
                        calls.forEach(Call::cancel)
                        throw error
                    }
                }
            }.awaitAll()
            reporter.cancel()
        }
    } catch (error: Throwable) {
        // The contiguous part is real; the next run restarts at its block boundary and fetches the rest again.
        val prefix = contiguousRawPrefix(segments, snapshot(), fromRaw)
        runCatching { onSafeOffset(prefix) }
        runCatching { onProgress(prefix, total) }
        throw error
    }
    onSafeOffset(null)
    onProgress(total, total)
}

private suspend fun fetchEntrySegment(
    item: DownloadItem,
    mapping: ZipEntryMapping,
    method: Int,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    segment: RawSegment,
    done: AtomicLongArray,
    index: Int,
    calls: MutableSet<Call>,
) {
    sink.openAt(segment.start).use { channel ->
        var failures = 0
        var drops = 0
        val dropBudget = DropRetryBudget()
        while (segment.start + done.get(index) < segment.endExclusive) {
            currentCoroutineContext().ensureActive()
            // A stored block is decoded whole, so a retry starts again at the block holding the next byte.
            val restart = mapping.resumePointFor(segment.start + done.get(index)).coerceAtLeast(segment.start)
            done.set(index, restart - segment.start)
            channel.position(restart)
            val range = mapping.archiveRangeForRaw(restart, segment.endExclusive)
            val call = client.newCall(archiveRequest(item, validator, range.first, range.last))
            calls += call
            val decoder = EntryDecoder(method, segment.endExclusive - restart) { buffer, offset, count ->
                val chunk = ByteBuffer.wrap(buffer, offset, count)
                while (chunk.hasRemaining()) channel.write(chunk)
                done.addAndGet(index, count.toLong())
            }
            try {
                call.execute().use { response ->
                    requireRange(response, range.first)
                    val input = (response.body ?: throw IOException("Download response is empty")).byteStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        decoder.accept(buffer, 0, read)
                        drops = 0
                        dropBudget.reset()
                    }
                }
                if (segment.start + done.get(index) < segment.endExclusive) {
                    throw DownloadTruncatedException("Segment ended before all bytes were received")
                }
                failures = 0
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (error is DownloadHttpException) throw error
                if (isNetworkDrop(error) &&
                    dropBudget.keepWaiting(android.os.SystemClock.elapsedRealtime(), PlaybackNetworkState.isOnline())
                ) {
                    drops++
                    if (!PlaybackNetworkState.isOnline()) PlaybackNetworkState.online.first { it }
                    delay(downloadNetworkRetryDelayMillis(drops))
                    continue
                }
                if (++failures > ARCHIVE_SEGMENT_RETRIES) throw error
                delay(1_000L * failures)
            } finally {
                calls -= call
                decoder.close()
            }
        }
        channel.force(true)
    }
}

private const val ARCHIVE_SEGMENT_RETRIES = 3

/** CRC-32 of the first [length] bytes of the sink, read back from disk. */
internal suspend fun crcOfSink(sink: DownloadSink, length: Long): Long {
    val crc = Crc32()
    var position = 0L
    while (position < length) {
        currentCoroutineContext().ensureActive()
        val chunk = minOf(1L shl 20, length - position).toInt()
        val bytes = sink.readAt(position, chunk)
        crc.update(bytes, 0, bytes.size)
        position += chunk
    }
    return crc.value
}

/**
 * Download-time unpack of any other registered format: the archive is read by Range requests through its
 * extractor and only the video lands in the sink. The sink's length is the resume point; the extractor skips
 * what is already there when it can (costing bandwidth, not space) or starts over. The extractor checks the CRC.
 */
private suspend fun transferRegistryEntry(
    item: DownloadItem,
    plan: ArchiveVideoPlan,
    sink: DownloadSink,
    client: OkHttpClient,
    onSafeOffset: (Long?) -> Unit,
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) {
    val total = plan.videoSize
    onSafeOffset(null)
    onHeaders(total, null)
    onProgress(sink.length().coerceAtMost(total), total)
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    val job = currentCoroutineContext()[kotlinx.coroutines.Job]
    job?.invokeOnCompletion { cancelled.set(true) }
    withContext(downloadDispatcher) {
        val source = HttpRangeSource.open(client, item.sourceUrl, item.sourceHeaders)
            ?: throw IOException("The server does not support partial downloads")
        try {
            val session = ArchiveExtractors.open(source) ?: throw IOException("Not a supported archive")
            val entry = session.listing.entries.getOrNull(plan.entryIndex)?.takeIf { it.path == plan.entryName }
                ?: singleVideoEntry(session.listing.entries)
                ?: throw IOException("The archive does not hold the expected video")
            // The sink is the output: written in place, never committed (the scheduler finalizes the file).
            val output = SinkArchiveOutput(sink, onCommit = { "" }, onAbort = { sink.truncate(0L) })
            try {
                val result = session.extract(entry, output, ArchiveCancel { cancelled.get() }) { progress ->
                    onProgress(progress.bytesDone, total)
                }
                when (result) {
                    is ExtractResult.Success -> Unit
                    is ExtractResult.Cancelled -> throw CancellationException("Download stopped")
                    is ExtractResult.CrcMismatch -> {
                        sink.truncate(0L)
                        throw ArchiveCrcException()
                    }
                    is ExtractResult.PasswordRequired -> throw IOException("The archive is password protected")
                    is ExtractResult.Unsupported -> throw IOException(result.reason)
                    is ExtractResult.Failed -> throw IOException(result.message, result.cause)
                }
            } finally {
                output.release()
            }
        } finally {
            source.close()
        }
    }
    onProgress(total, total)
}

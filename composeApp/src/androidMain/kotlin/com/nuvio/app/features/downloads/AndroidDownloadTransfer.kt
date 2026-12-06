package com.nuvio.app.features.downloads

import android.os.Process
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

internal suspend fun transferAndroidDownload(
    item: DownloadItem,
    sink: DownloadSink,
    validator: String?,
    client: OkHttpClient = downloadHttpClient,
    /** Highest byte of the file known to be contiguous; null when the file length can be trusted. */
    safeOffset: Long? = null,
    onSafeOffset: (Long?) -> Unit = {},
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Unit = coroutineScope {
    val activeCall = AtomicReference<Call?>()
    val transfer = async(downloadDispatcher) {
        try {
            require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
            var offset = sink.length()
            if (safeOffset != null && safeOffset < offset) {
                // A segmented run was cut off; only the contiguous part of the file is real.
                offset = safeOffset
                sink.truncate(offset)
            }
            var restarted = false
            var segmentsTried = false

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
                        validator?.let { header("If-Range", it) }
                    }
                }.build()
                val call = client.newCall(request)
                activeCall.set(call)
                ensureActive()
                var segmentPlan: List<DownloadSegment>? = null
                var segmentTotal = 0L
                var segmentValidator: String? = validator
                call.execute().use { response ->
                    if (response.code == 416 && offset > 0L && !restarted) {
                        offset = 0L
                        restarted = true
                        return@use
                    }
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
                    val resumed = response.code == 206
                    if (resumed && (range == null || range.first != offset)) {
                        throw IOException("Server returned an invalid download range")
                    }
                    val startingBytes = if (resumed) offset else 0L
                    val body = response.body ?: throw IOException("Download response is empty")
                    val contentLength = body.contentLength().takeIf { it >= 0L }
                    val totalBytes = range?.second ?: contentLength?.let { startingBytes + it }
                    val responseValidator = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                        ?: response.header("Last-Modified")
                    onHeaders(totalBytes, responseValidator)
                    if (!segmentsTried && totalBytes != null && totalBytes >= SEGMENTED_MIN_TOTAL_BYTES &&
                        (resumed || response.header("Accept-Ranges").equals("bytes", ignoreCase = true))) {
                        segmentsTried = true
                        val plan = planDownloadSegments(
                            startingBytes,
                            totalBytes,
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
                        sink.open(append = resumed && offset > 0L).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val size = input.read(buffer)
                                if (size == -1) break
                                output.write(buffer, 0, size)
                                downloaded += size
                                onProgress(downloaded, totalBytes)
                            }
                            output.fd.sync()
                        }
                    }
                    ensureActive()
                    if (totalBytes != null && downloaded != totalBytes) {
                        throw IOException("Download ended before all bytes were received")
                    }
                    return@async
                }
                val plan = segmentPlan ?: continue
                val start = plan.first().start
                if (start == 0L) sink.truncate(0L)
                val outcome = downloadSegments(
                    item = item, sink = sink, client = client, validator = segmentValidator,
                    segments = plan, from = start, total = segmentTotal,
                    onProgress = onProgress, onSafeOffset = onSafeOffset,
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

internal fun parseDownloadContentRange(value: String): Pair<Long, Long?>? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull()
    if (end < start || (total != null && end >= total)) return null
    return start to total
}

package com.nuvio.app.features.downloads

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
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Files at least this big are fetched in parallel segments when the server honours Range. */
internal const val SEGMENTED_MIN_TOTAL_BYTES = 50L * 1024 * 1024
internal const val SEGMENT_COUNT = 4
internal const val MIN_SEGMENT_BYTES = 8L * 1024 * 1024
private const val SEGMENT_RETRIES = 3

/** The download engine serves its loopback HTTP with this many workers; one segment holds one. */
internal const val ENGINE_HTTP_WORKERS = 8
internal const val TORRENT_MAX_SEGMENTS = 6

/**
 * Segments for one torrent file when [activeTorrents] share the engine's HTTP workers: more readers
 * keep several piece windows hot at once, but never more connections than the workers can serve.
 */
internal fun torrentSegmentCount(activeTorrents: Int): Int =
    (ENGINE_HTTP_WORKERS / activeTorrents.coerceAtLeast(1)).coerceIn(2, TORRENT_MAX_SEGMENTS)

/** Bytes `[start, endInclusive]` of the file, fetched by one connection. */
internal data class DownloadSegment(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1
}

/**
 * Splits `[from, total)` into at most [maxParts] near-equal segments, none under [minSegmentBytes].
 * Empty when the rest is too small to be worth more than one connection.
 */
internal fun planDownloadSegments(
    from: Long,
    total: Long,
    maxParts: Int = SEGMENT_COUNT,
    minSegmentBytes: Long = MIN_SEGMENT_BYTES,
): List<DownloadSegment> {
    val remaining = total - from
    if (from < 0L || remaining <= 0L) return emptyList()
    val parts = minOf(maxParts.toLong(), remaining / minSegmentBytes).toInt()
    if (parts < 2) return emptyList()
    val base = remaining / parts
    val extra = remaining % parts
    var cursor = from
    return List(parts) { index ->
        val size = base + if (index < extra) 1 else 0
        DownloadSegment(cursor, cursor + size - 1).also { cursor += size }
    }
}

/** First byte not yet contiguously written, given how many bytes of each segment are done. */
internal fun contiguousSegmentPrefix(segments: List<DownloadSegment>, done: LongArray, from: Long): Long {
    var prefix = from
    for ((index, segment) in segments.withIndex()) {
        prefix = segment.start + done[index]
        if (done[index] < segment.length) break
    }
    return prefix
}

internal class SegmentedOutcome(val prefix: Long, val error: Exception?)

/**
 * Downloads `[from, total)` in parallel segments written in place. Returns the contiguous prefix
 * that is on disk (the file is cut back to it) and the error that stopped it, if any, so the caller
 * can carry on with one connection from there. Cancellation is rethrown after the same cut.
 */
internal suspend fun downloadSegments(
    item: DownloadItem,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    segments: List<DownloadSegment>,
    from: Long,
    total: Long,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    onSafeOffset: (Long?) -> Unit,
): SegmentedOutcome {
    val done = AtomicLongArray(segments.size)
    val calls = ConcurrentHashMap.newKeySet<Call>()
    fun snapshot() = LongArray(segments.size) { done.get(it) }
    onSafeOffset(from)
    var failure: Exception? = null
    try {
        coroutineScope {
            val reporter = launch {
                while (true) {
                    delay(1_000L)
                    val state = snapshot()
                    onProgress(from + state.sum(), total)
                    onSafeOffset(contiguousSegmentPrefix(segments, state, from))
                }
            }
            segments.mapIndexed { index, segment ->
                async {
                    try {
                        fetchSegment(item, sink, client, validator, segment, done, index, calls)
                    } catch (error: Throwable) {
                        calls.forEach(Call::cancel)
                        throw error
                    }
                }
            }.awaitAll()
            reporter.cancel()
        }
    } catch (cancelled: CancellationException) {
        settle(sink, segments, snapshot(), from, onSafeOffset)
        throw cancelled
    } catch (error: Exception) {
        failure = error
    } finally {
        calls.forEach(Call::cancel)
    }
    val prefix = settle(sink, segments, snapshot(), from, onSafeOffset)
    if (failure == null) onProgress(total, total)
    return SegmentedOutcome(prefix, failure)
}

/** Cuts the file back to the contiguous prefix so its length is again a truthful resume point. */
private fun settle(
    sink: DownloadSink,
    segments: List<DownloadSegment>,
    done: LongArray,
    from: Long,
    onSafeOffset: (Long?) -> Unit,
): Long {
    val prefix = contiguousSegmentPrefix(segments, done, from)
    val complete = segments.indices.all { done[it] >= segments[it].length }
    if (!complete) runCatching { sink.truncate(prefix) }
    runCatching { onSafeOffset(if (complete) null else prefix) }
    return prefix
}

private suspend fun fetchSegment(
    item: DownloadItem,
    sink: DownloadSink,
    client: OkHttpClient,
    validator: String?,
    segment: DownloadSegment,
    done: AtomicLongArray,
    index: Int,
    calls: MutableSet<Call>,
) {
    sink.openAt(segment.start + done.get(index)).use { channel ->
        var failures = 0
        val buffer = ByteArray(64 * 1024)
        while (done.get(index) < segment.length) {
            currentCoroutineContext().ensureActive()
            val position = segment.start + done.get(index)
            // A failed write can leave the channel ahead of the confirmed bytes.
            channel.position(position)
            val request = Request.Builder().url(item.sourceUrl).apply {
                item.sourceHeaders.forEach { (key, value) ->
                    if (!key.equals("Range", true) && !key.equals("If-Range", true) &&
                        !key.equals("Accept-Encoding", true)) header(key, value)
                }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=$position-${segment.endInclusive}")
                validator?.let { header("If-Range", it) }
            }.build()
            val call = client.newCall(request)
            calls += call
            try {
                call.execute().use { response ->
                    if (response.code != 206) {
                        if (response.code in 400..499 && response.code != 429) throw DownloadHttpException(response.code)
                        throw IOException("Server did not honour the range request (HTTP ${response.code})")
                    }
                    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
                    if (range == null || range.first != position) throw IOException("Server returned an invalid download range")
                    val input = (response.body ?: throw IOException("Download response is empty")).byteStream()
                    while (done.get(index) < segment.length) {
                        currentCoroutineContext().ensureActive()
                        val wanted = minOf(buffer.size.toLong(), segment.length - done.get(index)).toInt()
                        val size = input.read(buffer, 0, wanted)
                        if (size == -1) throw IOException("Segment ended before all bytes were received")
                        val chunk = ByteBuffer.wrap(buffer, 0, size)
                        while (chunk.hasRemaining()) channel.write(chunk)
                        done.addAndGet(index, size.toLong())
                    }
                }
                failures = 0
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (error is DownloadHttpException || ++failures > SEGMENT_RETRIES) throw error
                delay(1_000L * failures)
            } finally {
                calls -= call
            }
        }
        channel.force(true)
    }
}

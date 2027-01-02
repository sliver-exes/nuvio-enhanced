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
import kotlinx.coroutines.flow.first
import com.nuvio.app.features.player.PlaybackNetworkState
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

private const val SEGMENT_RETRIES = 3
private const val RAMP_WINDOW_TICKS = 2 // fork:hosts:ramp: seconds per speed sample

/** The download engine serves its loopback HTTP with this many workers; one segment holds one. */
internal const val ENGINE_HTTP_WORKERS = 8
internal const val TORRENT_MAX_SEGMENTS = 6

/**
 * Segments for one torrent file when [activeTorrents] share the engine's HTTP workers: more readers
 * keep several piece windows hot at once, but never more connections than the workers can serve.
 */
internal fun torrentSegmentCount(activeTorrents: Int): Int =
    (ENGINE_HTTP_WORKERS / activeTorrents.coerceAtLeast(1)).coerceIn(2, TORRENT_MAX_SEGMENTS)

/**
 * What a stopped segmented run leaves on disk: the plan and how many bytes of each segment are written.
 * The persisted [done] never runs ahead of the file, so a resume only ever re-fetches, never skips.
 */
@Serializable
internal data class SegmentState(
    val segments: List<DownloadSegment>,
    val done: List<Long>,
    val total: Long,
    val validator: String? = null,
) {
    val from: Long get() = segments.firstOrNull()?.start ?: 0L

    /** The contiguous part of the file that is on disk. */
    val prefix: Long get() = contiguousSegmentPrefix(segments, done.toLongArray(), from)

    /** The byte ranges (half-open, sorted, merged) that are on disk: the bytes before [from] and each segment's done part. */
    fun finishedRanges(): List<Pair<Long, Long>> {
        val raw = buildList {
            if (from > 0L) add(0L to from)
            segments.forEachIndexed { index, segment -> if (done[index] > 0L) add(segment.start to segment.start + done[index]) }
        }
        return raw.fold(mutableListOf<Pair<Long, Long>>()) { merged, range ->
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.second) merged[merged.lastIndex] = last.first to maxOf(last.second, range.second)
            else merged += range
            merged
        }
    }

    /** Every byte already received, whether or not it sits behind a gap. */
    val receivedBytes: Long get() = from + done.sum()

    /**
     * True when this state describes [fileLength] bytes of a file of [totalBytes] well enough to
     * continue from it: same size, a sane plan that covers the file, and nothing claimed past the file's end.
     */
    fun isResumable(totalBytes: Long?, fileLength: Long): Boolean {
        if (totalBytes == null || totalBytes != total || segments.isEmpty() || done.size != segments.size) return false
        if (segments.first().start < 0L || segments.last().endInclusive != total - 1L) return false
        for (index in segments.indices) {
            val segment = segments[index]
            if (segment.endInclusive < segment.start) return false
            if (index > 0 && segment.start != segments[index - 1].endInclusive + 1L) return false
            if (done[index] < 0L || done[index] > segment.length) return false
        }
        val furthest = segments.indices.filter { done[it] > 0L }.maxOfOrNull { segments[it].start + done[it] } ?: from
        return fileLength >= furthest
    }
}

internal class SegmentedOutcome(val prefix: Long, val error: Exception?, val refusals: Int = 0)

/** fork:hosts — a host answered a segment with a status that a later try (fewer connections, a wait) can cure. */
internal class HostRefusedException(val statusCode: Int) : IOException("Host refused the request: HTTP $statusCode")

/**
 * fork:hosts — how many of a file's segments may hold a connection at once. It only shrinks: a refusal halves it
 * (once per burst, so eight segments refused together do not collapse it to one); the segments wait their turn.
 */
internal class ConnectionGate(initial: Int, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var running = 0
    private var lastShrinkAt = 0L

    @Volatile var allowed: Int = initial.coerceAtLeast(1)
        private set

    suspend fun acquire() {
        while (true) {
            synchronized(lock) {
                if (running < allowed) {
                    running++
                    return
                }
            }
            delay(40L)
        }
    }

    fun release() = synchronized(lock) { running = (running - 1).coerceAtLeast(0) }

    /** The Auto ramp moves the share up (or back to the last good count). Never above what was planned. */
    fun setAllowed(count: Int) = synchronized(lock) { allowed = count.coerceAtLeast(1) }

    /** The new share when this refusal shrank it, null when it was part of a burst already counted or is at one. */
    fun refuse(): Int? = synchronized(lock) {
        val now = clock()
        if (lastShrinkAt != 0L && now - lastShrinkAt < BURST_MS) return@synchronized null
        lastShrinkAt = now
        val next = (allowed / 2).coerceAtLeast(1)
        if (next == allowed) null else next.also { allowed = it }
    }

    private companion object {
        const val BURST_MS = 2_000L
    }
}

/**
 * Downloads `[from, total)` in parallel segments written in place, continuing each segment from
 * [initialDone] when given. Returns the contiguous prefix that is on disk and the error that stopped
 * it, if any; after an error the file is cut back to that prefix so the caller can carry on with one
 * connection from there. A cancellation is rethrown with every segment's progress kept and handed to
 * [onSegmentState], so the next run can continue each segment where it stopped.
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
    onSegmentState: (SegmentState?) -> Unit = {},
    initialDone: List<Long>? = null,
    gate: ConnectionGate? = null, // fork:hosts:gate
    /** Auto connections: raises [gate] while the total speed keeps rising (needs [gate]). */
    ramp: RampPlanner? = null, // fork:hosts:ramp
): SegmentedOutcome {
    val refusals = java.util.concurrent.atomic.AtomicInteger()
    val done = AtomicLongArray(segments.size)
    initialDone?.forEachIndexed { index, bytes -> done.set(index, bytes) }
    val calls = ConcurrentHashMap.newKeySet<Call>()
    fun snapshot() = LongArray(segments.size) { done.get(it) }
    fun stateOf(progress: LongArray) = SegmentState(segments, progress.toList(), total, validator)
    val resumedState = snapshot()
    onSegmentState(stateOf(resumedState))
    onSafeOffset(contiguousSegmentPrefix(segments, resumedState, from))
    if (initialDone != null) onProgress(from + resumedState.sum(), total)
    var failure: Exception? = null
    try {
        coroutineScope {
            val reporter = launch {
                var ticks = 0
                var sampledBytes = from + snapshot().sum()
                while (true) {
                    delay(1_000L)
                    val state = snapshot()
                    if (ramp != null && gate != null) {
                        // fork:hosts:ramp: a sample every two seconds; a refusal that shrank the gate ends the climb
                        if (gate.allowed < ramp.current) ramp.stopAt(gate.allowed)
                        if (++ticks % RAMP_WINDOW_TICKS == 0) {
                            val now = from + state.sum()
                            ramp.onSample((now - sampledBytes).toDouble() / RAMP_WINDOW_TICKS)?.let { gate.setAllowed(it) }
                            sampledBytes = now
                        }
                    }
                    onProgress(from + state.sum(), total)
                    onSegmentState(stateOf(state))
                    onSafeOffset(contiguousSegmentPrefix(segments, state, from))
                }
            }
            segments.mapIndexed { index, segment ->
                async {
                    try {
                        fetchSegment(item, sink, client, validator, segment, done, index, calls, gate, refusals)
                    } catch (error: Throwable) {
                        calls.forEach(Call::cancel)
                        throw error
                    }
                }
            }.awaitAll()
            reporter.cancel()
        }
    } catch (cancelled: CancellationException) {
        val kept = snapshot()
        runCatching { onSegmentState(stateOf(kept)) }
        runCatching { onSafeOffset(contiguousSegmentPrefix(segments, kept, from)) }
        throw cancelled
    } catch (error: Exception) {
        failure = error
    } finally {
        calls.forEach(Call::cancel)
    }
    val finished = snapshot()
    val prefix = contiguousSegmentPrefix(segments, finished, from)
    if (ramp != null) AdaptiveHostLimits.rememberBest(item.sourceUrl, ramp.best) // fork:hosts:ramp
    // fork:resume:keep-ranges: a link that is refused for good (expired) keeps every finished range for the next link.
    val keepRanges = (failure as? DownloadHttpException)?.let { isExpiredLinkStatus(it.statusCode) } == true
    if (failure != null && keepRanges) {
        runCatching { onSegmentState(stateOf(finished)) }
        runCatching { onSafeOffset(prefix) }
        runCatching { onProgress(from + finished.sum(), total) }
    } else if (failure == null) {
        runCatching { onSegmentState(null) }
        runCatching { onSafeOffset(null) }
        onProgress(total, total)
    } else {
        // The caller carries on with one connection that appends, so the file must end at the prefix.
        runCatching { sink.truncate(prefix) }
        runCatching { onSegmentState(null) }
        runCatching { onSafeOffset(prefix) }
        runCatching { onProgress(prefix, total) }
    }
    return SegmentedOutcome(prefix, failure, refusals.get())
}

/** Shows a download as waiting for the network while a segment's connection is down, and clears it with the next byte. */
internal class DropWaitMark(private val id: String, private val onDrop: () -> Unit = {}) {
    private var marked = false

    fun dropped() {
        marked = true
        DownloadNetworkWait.set(id, true)
        onDrop()
    }

    fun progressed() {
        if (!marked) return
        marked = false
        DownloadNetworkWait.set(id, false)
    }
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
    gate: ConnectionGate?,
    refusals: java.util.concurrent.atomic.AtomicInteger,
) {
    sink.openAt(segment.start + done.get(index)).use { channel ->
        var failures = 0
        var refused = 0
        var drops = 0
        val dropBudget = DropRetryBudget()
        val waitMark = DropWaitMark(item.id) { DownloadPowerLocks.release(item.fileName) }
        val buffer = ByteArray(64 * 1024)
        while (done.get(index) < segment.length) {
            currentCoroutineContext().ensureActive()
            val position = segment.start + done.get(index)
            // A failed write can leave the channel ahead of the confirmed bytes.
            channel.position(position)
            val request = Request.Builder().url(item.sourceUrl).apply {
                downloadRequestHeaders(item.sourceHeaders).forEach { (key, value) -> // fork:hosts:headers
                    if (!key.equals("Range", true) && !key.equals("If-Range", true) &&
                        !key.equals("Accept-Encoding", true)) header(key, value)
                }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=$position-${segment.endInclusive}")
                validator?.let { header("If-Range", it) }
            }.build()
            gate?.acquire() // fork:hosts:gate
            val call = client.newCall(request)
            calls += call
            try {
                call.execute().use { response ->
                    if (response.code != 206) {
                        if (isHostRefusalStatus(response.code)) throw HostRefusedException(response.code) // fork:hosts:refusal
                        if (response.code in 400..499 && response.code != 429) throw DownloadHttpException(response.code)
                        throw IOException("Server did not honour the range request (HTTP ${response.code})")
                    }
                    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
                    if (range == null || range.first != position) throw IOException("Server returned an invalid download range")
                    if (looksLikePageContentType(response.header("Content-Type"))) throw DownloadNotMediaException()
                    val input = (response.body ?: throw IOException("Download response is empty")).byteStream()
                    while (done.get(index) < segment.length) {
                        currentCoroutineContext().ensureActive()
                        val wanted = minOf(buffer.size.toLong(), segment.length - done.get(index)).toInt()
                        val size = input.read(buffer, 0, wanted)
                        if (size == -1) throw DownloadTruncatedException("Segment ended before all bytes were received")
                        val chunk = ByteBuffer.wrap(buffer, 0, size)
                        while (chunk.hasRemaining()) channel.write(chunk)
                        done.addAndGet(index, size.toLong())
                        refused = 0
                        drops = 0
                        dropBudget.reset()
                        waitMark.progressed()
                        // fork:hotfix451: the player reading this file from the source gets the bandwidth first
                        if (StreamingPriority.downloadShouldYield(item.id)) delay(StreamingPriority.YIELD_PAUSE_MS)
                    }
                }
                failures = 0
                drops = 0
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (error is HostRefusedException) {
                    // fork:hosts:refusal: never fails the download at once. Fewer connections, a wait, and the original
                    // link is asked again (a fresh redirect); only a host that refuses even that fails the segment.
                    refusals.incrementAndGet()
                    gate?.refuse()?.let { share -> AdaptiveHostLimits.refused(item.sourceUrl, share * 2) }
                    if (++refused > REFUSAL_RETRIES) throw DownloadHttpException(error.statusCode)
                    delay(refusalBackoffMillis(refused))
                    continue
                }
                if (error is DownloadHttpException || error is DownloadNotMediaException) throw error
                if (isNetworkDrop(error)) {
                    // A dropped connection is waited out: this segment asks again from its own offset, never giving up.
                    // Online with no byte for 10 minutes is not waited out (see DropRetryBudget); it fails as before.
                    if (dropBudget.keepWaiting(android.os.SystemClock.elapsedRealtime(), PlaybackNetworkState.isOnline())) {
                        drops++
                        waitMark.dropped()
                        if (!PlaybackNetworkState.isOnline()) PlaybackNetworkState.online.first { it }
                        delay(downloadNetworkRetryDelayMillis(drops))
                        continue
                    }
                }
                if (++failures > SEGMENT_RETRIES) throw error
                delay(1_000L * failures)
            } finally {
                calls -= call
                gate?.release() // fork:hosts:gate
            }
        }
        channel.force(true)
    }
}

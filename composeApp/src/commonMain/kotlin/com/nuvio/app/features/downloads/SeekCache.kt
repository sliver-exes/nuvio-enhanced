package com.nuvio.app.features.downloads

import kotlin.math.max
import kotlin.math.min

/**
 * The "Seek cache" preference: how much disk a source that ignores byte ranges may use while it plays.
 * [capBytes] is the most one playback may take; null means only the free space limits it.
 */
internal enum class SeekCacheSetting(val storageValue: String, val capBytes: Long?) {
    Auto("auto", null),
    Gb2("2gb", 2L * GIB),
    Gb5("5gb", 5L * GIB),
    Off("off", 0L);

    companion object {
        val DEFAULT = Auto

        fun fromStorage(value: String?): SeekCacheSetting = entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}

private const val GIB = 1024L * 1024 * 1024

/** Free space that is always left alone. */
internal const val SEEK_CACHE_RESERVE_BYTES = 500L * 1024 * 1024

/** The smallest rolling window worth keeping; with less room the source stays unseekable. */
internal const val SEEK_CACHE_MIN_WINDOW_BYTES = 200L * 1024 * 1024

/** How a no-Range source is cached for one playback. */
internal sealed interface SeekCacheMode {
    /** No cache: the source plays as it is, unseekable. */
    data object None : SeekCacheMode

    /** The whole file is kept; it can become the download of the same item. */
    data object Full : SeekCacheMode

    /** A ring of [windowBytes] around the playhead. */
    data class Window(val windowBytes: Long) : SeekCacheMode
}

/**
 * Picks the cache mode from the preference, the file size and the free space. The budget is the free
 * space minus [SEEK_CACHE_RESERVE_BYTES], limited by the preference and by the file size. A budget that
 * holds the file caches it all; one of at least [SEEK_CACHE_MIN_WINDOW_BYTES] gives a rolling window;
 * anything less gives no cache. [freeBytes] of 0 or less means the free space is unknown: no cache.
 */
internal fun decideSeekCache(setting: SeekCacheSetting, fileBytes: Long, freeBytes: Long): SeekCacheMode {
    if (setting == SeekCacheSetting.Off || fileBytes <= 0L || freeBytes <= 0L) return SeekCacheMode.None
    var budget = freeBytes - SEEK_CACHE_RESERVE_BYTES
    setting.capBytes?.let { budget = min(budget, it) }
    budget = min(budget, fileBytes)
    return when {
        budget >= fileBytes -> SeekCacheMode.Full
        budget >= SEEK_CACHE_MIN_WINDOW_BYTES -> SeekCacheMode.Window(budget)
        else -> SeekCacheMode.None
    }
}

/** A piece of the cache file: [length] bytes at [fileOffset]. */
internal data class RingSegment(val fileOffset: Long, val length: Int)

/**
 * Where [length] bytes of the stream at [offset] live in a cache file of [capacity] bytes (stream
 * offset modulo capacity). A write or read that crosses the end of the file continues at its start.
 */
internal fun ringSegments(offset: Long, length: Int, capacity: Long): List<RingSegment> {
    require(capacity > 0L && offset >= 0L && length >= 0)
    if (length == 0) return emptyList()
    val start = offset % capacity
    val first = min(length.toLong(), capacity - start).toInt()
    return if (first == length) listOf(RingSegment(start, length)) else listOf(RingSegment(start, first), RingSegment(0L, length - first))
}

/**
 * Which stream bytes the cache holds and what the fetcher should do next. Bytes `[low, frontier)` are
 * on disk, in a ring of [capacity] bytes; a window as big as the file never evicts, so its file is the
 * plain prefix (the layout a download's .part has). Not thread safe: the owner serialises calls.
 *
 * The playhead drives it. A read ahead of the frontier waits for the stream to arrive; one too far
 * ahead to be worth streaming through makes the stream skip. A read before [low] makes the stream
 * start over, skipping to just before the position. The fetcher stops storing when it is
 * `capacity - backBytes` ahead of the playhead, so the [backBytes] behind it survive.
 */
internal class SeekCacheWindow(
    val total: Long,
    val capacity: Long,
    val backBytes: Long = defaultBackBytes(capacity),
) {
    init {
        require(total > 0L && capacity > 0L && backBytes in 0L until capacity)
    }

    /** The file is held entirely: nothing is evicted, nothing waits for the playhead. */
    val keepsEverything: Boolean get() = capacity >= total

    var low: Long = 0L
        private set

    /** The next byte to store. */
    var frontier: Long = 0L
        private set

    var playhead: Long = 0L
        private set

    private var skipTo: Long? = null
    private var restartAt: Long? = null

    val isComplete: Boolean get() = low == 0L && frontier >= total

    /** The reading position plus how far the cache must move to serve it; see [request]. */
    fun availableAt(position: Long): Long = if (position in low until frontier) frontier - position else 0L

    /**
     * A reader wants [position]. Returns the bytes readable from it right now (0 means wait) and
     * records what the fetcher must do to serve it.
     */
    fun request(position: Long): Long {
        if (position < 0L || position >= total) return 0L
        playhead = position
        val available = availableAt(position)
        if (available > 0L) {
            skipTo = null
            restartAt = null
            return available
        }
        when {
            keepsEverything -> Unit
            position < low -> {
                restartAt = max(0L, position - backBytes)
                skipTo = null
            }
            position - frontier > capacity - backBytes -> {
                skipTo = max(frontier, position - backBytes)
                restartAt = null
            }
        }
        return 0L
    }

    /** What the fetcher does next, given where its stream is. */
    fun nextStep(streamPosition: Long): FetchStep {
        restartAt?.let { target ->
            restartAt = null
            low = target
            frontier = target
            return FetchStep.Reopen
        }
        skipTo?.let { target ->
            skipTo = null
            if (target > frontier) {
                low = target
                frontier = target
            }
        }
        if (frontier >= total) return FetchStep.Done
        // The stream is behind the next byte to store (after a reopen or a skip): read through without storing.
        if (streamPosition < frontier) return FetchStep.Discard(frontier - streamPosition)
        // A stream ahead of the frontier cannot go back: it has to start over.
        if (streamPosition > frontier) return FetchStep.Reopen
        val room = if (keepsEverything) total - frontier else capacity - backBytes - (frontier - max(playhead, low))
        return if (room > 0L) FetchStep.Store(min(room, total - frontier)) else FetchStep.Wait
    }

    /** [count] bytes were written at the frontier. */
    fun stored(count: Int) {
        frontier += count
        low = max(low, frontier - capacity)
    }

    /** Drops everything: the source turned out to serve other bytes than the ones stored. */
    fun reset() {
        low = 0L
        frontier = 0L
        skipTo = null
        restartAt = null
    }

    /**
     * 0..1 progress of a pending catch-up or skip, for a "caching" indicator: how far the stream is
     * through the bytes it must read before it can serve the playhead. Null when nothing is pending.
     */
    fun catchUpFraction(streamPosition: Long): Float? =
        if (streamPosition < frontier && frontier > 0L) streamPosition.toFloat() / frontier.toFloat() else null

    companion object {
        fun defaultBackBytes(capacity: Long): Long = min(capacity / 4, 256L * 1024 * 1024)
    }
}

internal sealed interface FetchStep {
    data object Done : FetchStep

    /** Nothing to do until the playhead moves: the cache is as far ahead as it may be. */
    data object Wait : FetchStep

    /** Close the stream and open it again from the start. */
    data object Reopen : FetchStep

    /** Read and drop up to [bytes] bytes. */
    data class Discard(val bytes: Long) : FetchStep

    /** Read and store up to [bytes] bytes at the frontier. */
    data class Store(val bytes: Long) : FetchStep
}

/**
 * What the seek gate needs to know about the cache of the playing source; null for a source without one.
 * [cachedFraction] is how much of the file, from the start, is on disk (0..1).
 */
internal data class SeekCacheView(
    val mode: SeekCacheMode,
    val complete: Boolean,
    val cachedFraction: Float,
)

/** Whether a source is Matroska (or WebM), from its file name, its URL path or its content type. */
internal fun isMatroskaSource(names: List<String?>, contentType: String?): Boolean =
    contentType?.substringBefore(';')?.trim()?.lowercase()?.let { it.contains("matroska") || it == "video/webm" } == true ||
        names.any { name ->
            val lower = name?.lowercase().orEmpty()
            lower.endsWith(".mkv") || lower.endsWith(".mka") || lower.endsWith(".webm")
        }

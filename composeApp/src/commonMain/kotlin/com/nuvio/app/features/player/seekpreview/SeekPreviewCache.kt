package com.nuvio.app.features.player.seekpreview

import kotlin.math.abs

/** Frames keyed by time bucket, least recently used evicted first. */
internal class SeekPreviewCache<T : Any>(private val maxEntries: Int) {
    private val entries = LinkedHashMap<Long, T>()

    val size: Int get() = entries.size

    operator fun contains(bucket: Long): Boolean = entries.containsKey(bucket)

    /** Returns the frame and marks it as recently used. */
    fun get(bucket: Long): T? = entries.remove(bucket)?.also { entries[bucket] = it }

    fun peek(bucket: Long): T? = entries[bucket]

    fun put(bucket: Long, value: T) {
        entries.remove(bucket)
        entries[bucket] = value
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    /** The cached bucket closest to [positionMs], if any. */
    fun nearest(positionMs: Long): Pair<Long, T>? {
        var bestKey: Long? = null
        var bestDistance = Long.MAX_VALUE
        for (key in entries.keys) {
            val distance = abs(key - positionMs)
            if (distance < bestDistance) {
                bestDistance = distance
                bestKey = key
            }
        }
        val key = bestKey ?: return null
        return key to entries.getValue(key)
    }

    fun clear() = entries.clear()
}

/** Milliseconds to wait before the next frame request may go out; 0 when it may go now. */
internal fun requestWaitMs(sinceLastRequestMs: Long?, intervalMs: Long): Long =
    if (sinceLastRequestMs == null) 0L else (intervalMs - sinceLastRequestMs).coerceAtLeast(0L)

package com.nuvio.app.features.p2p

/** Kept free on top of what a cache or download needs, for the app's own databases and files. */
internal const val STORAGE_MARGIN_BYTES = 512L * 1024L * 1024L

internal fun hasRoomFor(freeBytes: Long, needBytes: Long, marginBytes: Long = STORAGE_MARGIN_BYTES): Boolean =
    freeBytes - marginBytes >= needBytes

private val DISK_CACHE_SIZES_LARGEST_FIRST = listOf(P2pCacheSize.GB_10, P2pCacheSize.GB_5, P2pCacheSize.GB_2)

/**
 * The largest disk cache not above [requested] that fits in [freeBytes] (the free space plus what the
 * cache already holds), or null when not even the smallest does. Memory-only and no cache need no disk.
 */
internal fun affordableCacheSize(requested: P2pCacheSize, freeBytes: Long): P2pCacheSize? {
    if (requested.bytes == 0L) return requested
    return DISK_CACHE_SIZES_LARGEST_FIRST.firstOrNull { it.bytes <= requested.bytes && hasRoomFor(freeBytes, it.bytes) }
}

/**
 * Disk a download still needs: the rest of the file, plus for a torrent the engine's own cache
 * (up to 2 GB, never more than the file) that lives on the same volume.
 */
internal fun downloadDiskNeedBytes(remainingBytes: Long, torrent: Boolean): Long {
    val remaining = remainingBytes.coerceAtLeast(0L)
    return if (torrent) remaining + minOf(remaining, P2pCacheSize.GB_2.bytes) else remaining
}

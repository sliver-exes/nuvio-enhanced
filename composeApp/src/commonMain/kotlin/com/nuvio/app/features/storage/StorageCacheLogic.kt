package com.nuvio.app.features.storage

import kotlinx.serialization.Serializable

/** The caches the Storage & cache screen lists. */
internal enum class CacheKind { Metadata, Art, Listings, Index, Downloads }

/**
 * The size limits in MB. Metadata defaults to 50 MB; listings are cheap to rebuild and get less. The art limit is the
 * app's image cache: null means the system default (what the image loader sizes itself), a number only once the user set one.
 */
@Serializable
internal data class StorageCaps(
    val metadataMb: Int = DEFAULT_METADATA_MB,
    val artMb: Int? = null,
    val listingsMb: Int = DEFAULT_LISTINGS_MB,
) {
    /** The limit of [kind] in MB, or null for a kind that has none (the index and downloads are not trimmed). */
    fun capMb(kind: CacheKind): Int? = when (kind) {
        CacheKind.Metadata -> metadataMb
        CacheKind.Art -> artMb
        CacheKind.Listings -> listingsMb
        CacheKind.Index, CacheKind.Downloads -> null
    }

    fun withCap(kind: CacheKind, mb: Int): StorageCaps {
        val value = mb.coerceIn(MIN_MB, MAX_MB)
        return when (kind) {
            CacheKind.Metadata -> copy(metadataMb = value)
            CacheKind.Art -> copy(artMb = value)
            CacheKind.Listings -> copy(listingsMb = value)
            CacheKind.Index, CacheKind.Downloads -> this
        }
    }

    /** The same caps with every value in range, for a file that was edited or came from another version. */
    fun sane(): StorageCaps = StorageCaps(metadataMb.coerceIn(MIN_MB, MAX_MB), artMb?.coerceIn(MIN_MB, MAX_MB), listingsMb.coerceIn(MIN_MB, MAX_MB))

    companion object {
        const val DEFAULT_METADATA_MB = 50
        const val DEFAULT_LISTINGS_MB = 25
        const val MIN_MB = 5
        const val MAX_MB = 500
    }
}

internal object StorageCachePlan {
    /** A cap typed by the user, or null when it is not a number in range. */
    fun parseCapMb(text: String): Int? =
        text.trim().toIntOrNull()?.takeIf { it in StorageCaps.MIN_MB..StorageCaps.MAX_MB }

    /**
     * What "Clear all caches" clears: the three real caches, always. The cloud index (a rebuild costs remote calls)
     * and downloads (the user's files) only when they were ticked.
     */
    fun kindsToClear(includeIndex: Boolean, includeDownloads: Boolean): List<CacheKind> = buildList {
        add(CacheKind.Metadata)
        add(CacheKind.Art)
        add(CacheKind.Listings)
        if (includeIndex) add(CacheKind.Index)
        if (includeDownloads) add(CacheKind.Downloads)
    }

    /** One remote's share of the index file, by its file count: a remote has no file of its own. */
    fun indexShare(totalBytes: Long, remoteFiles: Long, allFiles: Long): Long {
        if (totalBytes <= 0 || remoteFiles <= 0 || allFiles <= 0) return 0L
        return (totalBytes.toDouble() * (remoteFiles.toDouble() / allFiles.toDouble())).toLong().coerceAtMost(totalBytes)
    }

    /** How full a cache is, 0..1, or null when it has no limit. */
    fun fill(bytes: Long, capMb: Int?): Float? {
        if (capMb == null || capMb <= 0) return null
        return (bytes.toDouble() / (capMb * 1024.0 * 1024.0)).coerceIn(0.0, 1.0).toFloat()
    }
}

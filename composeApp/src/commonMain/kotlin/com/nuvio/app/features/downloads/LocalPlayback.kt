package com.nuvio.app.features.downloads

/** A file on this device (`file:` or a SAF `content:` document): no network, no seek cache, no range probing. */
internal fun isLocalPlaybackSource(url: String?): Boolean =
    url != null && isLocalDownloadSourceUrl(url.trim())

/**
 * The download that should play a title instead of a stream: the entry with this [videoId] first, then the
 * movie or episode slot. [resolve] says whether an entry can play now (its finished file, or the file it
 * replaces) and returns the entry to play. Every play path goes through here so none of them prefers a stream.
 */
internal fun selectPlayableDownload(
    items: List<DownloadItem>,
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
    resolve: (DownloadItem) -> DownloadItem?,
): DownloadItem? {
    val normalizedVideoId = videoId?.trim().orEmpty()
    if (normalizedVideoId.isNotBlank()) {
        items.firstNotNullOfOrNull { if (it.videoId == normalizedVideoId) resolve(it) else null }?.let { return it }
    }
    val normalizedParentMetaId = parentMetaId.trim()
    return if (seasonNumber != null && episodeNumber != null) {
        items.firstNotNullOfOrNull {
            if (it.parentMetaId == normalizedParentMetaId &&
                it.seasonNumber == seasonNumber &&
                it.episodeNumber == episodeNumber
            ) resolve(it) else null
        }
    } else {
        items.firstNotNullOfOrNull {
            if (it.parentMetaId == normalizedParentMetaId && it.seasonNumber == null && it.episodeNumber == null) {
                resolve(it)
            } else {
                null
            }
        }
    }
}

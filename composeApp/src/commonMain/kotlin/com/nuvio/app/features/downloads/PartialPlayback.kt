package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Play while a download is still running. A transfer writes one stream from byte 0 onwards (and a
 * resume appends at the file length), so [DownloadItem.downloadedBytes] is also the contiguous
 * prefix on disk. The player reads the download's own source instead of the half-written file:
 * the source URL for a direct download, the download engine's loopback stream for a torrent.
 */
internal object PartialPlayback {
    const val MIN_BYTES = 20L * 1024 * 1024

    /** Play is offered once 5% (1/20) and at least [MIN_BYTES] are contiguous from the start. */
    fun isPlayable(contiguousBytes: Long, totalBytes: Long?): Boolean {
        val total = totalBytes?.takeIf { it > 0L } ?: return false
        return contiguousBytes >= MIN_BYTES && contiguousBytes * 20L >= total
    }
}

internal data class PartialPlaySource(val url: String, val headers: Map<String, String>)

/** Loopback stream URLs of torrent downloads that are running right now, by download id. */
internal object LiveDownloadSources {
    private val urls = MutableStateFlow<Map<String, String>>(emptyMap())

    fun put(id: String, url: String) = urls.update { it + (id to url) }

    fun remove(id: String) = urls.update { it - id }

    fun urlFor(id: String): String? = urls.value[id]
}

internal fun DownloadItem.partialPlaySource(): PartialPlaySource? {
    if (status != DownloadStatus.Downloading && status != DownloadStatus.Paused) return null
    if (torrent != null) {
        val url = LiveDownloadSources.urlFor(id) ?: return null
        return PartialPlaySource(url, emptyMap())
    }
    if (!isDownloadableDirectUrl(sourceUrl)) return null
    return PartialPlaySource(sourceUrl.trim(), sourceHeaders)
}

internal fun DownloadItem.canPlayPartially(): Boolean =
    PartialPlayback.isPlayable(downloadedBytes, totalBytes) && partialPlaySource() != null

internal fun DownloadsRepository.findPartialPlayableDownload(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): DownloadItem? {
    ensureLoaded()
    val normalizedVideoId = videoId?.trim().orEmpty()
    val normalizedParent = parentMetaId.trim()
    return uiState.value.items.firstOrNull { item ->
        val matches = if (normalizedVideoId.isNotBlank() && item.videoId == normalizedVideoId) {
            true
        } else {
            item.parentMetaId == normalizedParent &&
                item.seasonNumber == seasonNumber &&
                item.episodeNumber == episodeNumber
        }
        matches && item.canPlayPartially()
    }
}

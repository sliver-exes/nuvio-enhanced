package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Play while a download is still running. A transfer writes one stream from byte 0 onwards (and a
 * resume appends at the file length), so [DownloadItem.downloadedBytes] is also the contiguous
 * prefix on disk. A direct download with a usable local .part plays that file as it grows
 * ([localPartialSource]); otherwise the player reads the download's own source: the source URL for
 * a direct download, the download engine's loopback stream for a torrent.
 */
internal object PartialPlayback {
    const val MIN_BYTES = 20L * 1024 * 1024

    /** Play is offered once 5% (1/20) and at least [MIN_BYTES] are contiguous from the start. */
    fun isPlayable(contiguousBytes: Long, totalBytes: Long?): Boolean {
        val total = totalBytes?.takeIf { it > 0L } ?: return false
        return contiguousBytes >= MIN_BYTES && contiguousBytes * 20L >= total
    }
}

/**
 * A download's .part file on disk. [finalUri] is where the finished file will be, and is what the
 * player is given as its URL: the finished file keeps working after the .part is renamed to it.
 */
internal data class PartialFileLocation(
    val partPath: String,
    val finalPath: String,
    val finalUri: String,
    val partSizeBytes: Long,
)

/** A .part file that is still being written; the player follows it past its current end. */
internal class GrowingLocalFile(
    val partPath: String,
    val finalPath: String,
    val totalBytes: Long?,
    /** True while the download writes to [partPath]; false once it is paused, stopped or done. */
    val isRunning: () -> Boolean,
)

internal data class PartialPlaySource(
    val url: String,
    val headers: Map<String, String>,
    val growing: GrowingLocalFile? = null,
)

/** Growing local files the player may be reading, by the URL the player was given. */
internal object GrowingLocalFiles {
    private val files = MutableStateFlow<Map<String, GrowingLocalFile>>(emptyMap())

    fun put(url: String, file: GrowingLocalFile) = files.update { it + (url to file) }

    fun remove(url: String) = files.update { it - url }

    fun forUrl(url: String): GrowingLocalFile? = files.value[url]

    /**
     * The libmpv URL for [url] when it is a growing file whose .part still exists: mpv's
     * `appending://PATH` plays a local file "assuming it's being appended to".
     */
    fun mpvAppendingSource(url: String, partExists: (String) -> Boolean): String? {
        val file = forUrl(url) ?: return null
        if (!partExists(file.partPath)) return null
        return "appending://${file.partPath}"
    }
}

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

/**
 * A direct download plays from its own growing .part file when that file holds the contiguous
 * prefix the item reports; null keeps the source URL ([partialPlaySource]).
 */
internal fun DownloadItem.localPartialSource(
    location: PartialFileLocation?,
    isRunning: () -> Boolean = { false },
): PartialPlaySource? {
    if (location == null || torrent != null) return null
    if (status != DownloadStatus.Downloading && status != DownloadStatus.Paused) return null
    if (location.partSizeBytes < downloadedBytes) return null
    if (!PartialPlayback.isPlayable(location.partSizeBytes, totalBytes)) return null
    return PartialPlaySource(
        url = location.finalUri,
        headers = emptyMap(),
        growing = GrowingLocalFile(
            partPath = location.partPath,
            finalPath = location.finalPath,
            totalBytes = totalBytes?.takeIf { it > 0L },
            isRunning = isRunning,
        ),
    )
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

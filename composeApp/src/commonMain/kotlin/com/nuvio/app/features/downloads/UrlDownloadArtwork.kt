package com.nuvio.app.features.downloads

/**
 * The artwork a bare-link download (the in-app browser's Download) is queued with, taken from the title page the
 * browser was opened from. Only pictures: the record keeps its browser id, so the downloads list, the library and
 * the file matching treat it as before.
 */
internal class UrlDownloadArtwork(
    val poster: String?,
    val background: String?,
    val logo: String?,
    val episodeThumbnail: String?,
) {
    val isEmpty: Boolean get() = listOf(poster, background, logo, episodeThumbnail).all { it.isNullOrBlank() }
}

internal fun DownloadItem.withUrlArtwork(artwork: UrlDownloadArtwork?): DownloadItem =
    if (artwork == null || artwork.isEmpty) this else copy(
        poster = artwork.poster?.takeIf { it.isNotBlank() },
        background = artwork.background?.takeIf { it.isNotBlank() },
        logo = artwork.logo?.takeIf { it.isNotBlank() },
        episodeThumbnail = artwork.episodeThumbnail?.takeIf { it.isNotBlank() },
    )

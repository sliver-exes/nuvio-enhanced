package com.nuvio.app.features.downloads

import com.nuvio.app.core.ui.NuvioToastController

/**
 * Maps a selection to the download item ids it stands for. In a show page the ids already are episode
 * ids; in the root list an id is a movie id or a show key that expands to all of that show's episodes.
 */
internal fun selectedDownloadItemIds(
    items: List<DownloadItem>,
    selectedIds: Set<String>,
    inShowPage: Boolean,
): List<String> =
    if (inShowPage) {
        selectedIds.toList()
    } else {
        items
            .filter { it.id in selectedIds || (it.isEpisode && showKey(it.parentMetaId) in selectedIds) } // fork:dl:select-active
            .map { it.id }
    }

/** File URIs of the completed items among [ids], in list order. Incomplete or missing files are skipped. */
internal fun shareableFileUris(
    items: List<DownloadItem>,
    ids: Collection<String>,
    resolve: (DownloadItem) -> String? = { DownloadsPlatformDownloader.resolveLocalFileUri(it.localFileUri, it.fileName) },
): List<String> {
    val wanted = ids.toSet()
    return items
        .filter { it.id in wanted && it.status == DownloadStatus.Completed }
        .mapNotNull(resolve)
        .filter { it.isNotBlank() }
}

/** Opens the system share sheet for the completed files among [ids]; shows a toast when there is nothing to share. */
internal fun shareDownloads(
    items: List<DownloadItem>,
    ids: Collection<String>,
    nothingToShareText: String,
    failedText: String,
) {
    val uris = shareableFileUris(items, ids)
    when {
        uris.isEmpty() -> NuvioToastController.show(nothingToShareText)
        !DownloadsPlatformDownloader.shareFiles(uris) -> NuvioToastController.show(failedText)
    }
}

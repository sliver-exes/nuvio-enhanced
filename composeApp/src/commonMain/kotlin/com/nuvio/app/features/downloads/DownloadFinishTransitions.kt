package com.nuvio.app.features.downloads

internal enum class DownloadFinishKind { Completed, Failed }

internal data class DownloadFinishEvent(
    val item: DownloadItem,
    val kind: DownloadFinishKind,
)

/**
 * Items that moved into Completed or Failed since [previous]. An item with no earlier status
 * (first snapshot after launch) never counts, so reloading saved downloads stays silent.
 */
internal fun finishedTransitions(
    previous: Map<String, DownloadStatus>,
    items: List<DownloadItem>,
): List<DownloadFinishEvent> = items.mapNotNull { item ->
    val before = previous[item.id] ?: return@mapNotNull null
    if (before == item.status) return@mapNotNull null
    when (item.status) {
        DownloadStatus.Completed -> DownloadFinishEvent(item, DownloadFinishKind.Completed)
        DownloadStatus.Failed -> DownloadFinishEvent(item, DownloadFinishKind.Failed)
        else -> null
    }
}

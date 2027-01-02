package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Whether download [id] waits for the network. Only a change of this answer recomposes the caller, not every set() of any row. */
@Composable
internal fun rememberWaitingForNetwork(id: String): Boolean {
    val waiting = DownloadNetworkWait.waiting.collectAsState()
    return remember(id) { derivedStateOf { id in waiting.value } }.value
}

@Composable
internal fun downloadStatusText(item: DownloadItem): String {
    val size = if (item.totalBytes != null && item.totalBytes > 0L) {
        "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}"
    } else {
        formatBytes(item.downloadedBytes)
    }

    val waitingForNetwork = rememberWaitingForNetwork(item.id)
    return when (item.status) {
        DownloadStatus.Downloading -> if (item.extracting) {
            stringResource(Res.string.downloads_status_extracting_size, size)
        } else if (waitingForNetwork) {
            stringResource(Res.string.downloads_status_waiting_network)
        } else {
            stringResource(Res.string.downloads_status_downloading, size)
        }
        DownloadStatus.Queued -> stringResource(Res.string.downloads_status_queued)
        DownloadStatus.Paused -> if (item.errorMessage == DOWNLOAD_FOLDER_UNAVAILABLE) {
            stringResource(Res.string.downloads_status_folder_unavailable)
        } else {
            stringResource(Res.string.downloads_status_paused, size)
        }
        DownloadStatus.Completed -> stringResource(
            Res.string.downloads_status_completed,
            formatBytes(item.totalBytes?.takeIf { it > 0L } ?: item.downloadedBytes),
        )
        DownloadStatus.Failed -> if (item.errorMessage == DOWNLOAD_OTHER_FILE) {
            stringResource(Res.string.downloads_status_other_file) // fork:resume:other-file
        } else {
            item.errorMessage ?: stringResource(Res.string.downloads_status_failed)
        }
    }
}

@Composable
internal fun downloadActivitySummary(counts: DownloadStatusCounts): String? = listOf(
    counts.downloading to Res.string.downloads_summary_downloading,
    counts.queued to Res.string.downloads_summary_queued,
    counts.paused to Res.string.downloads_summary_paused,
    counts.failed to Res.string.downloads_summary_failed,
).filter { (count, _) -> count > 0 }
    .map { (count, label) -> stringResource(label, count) }
    .joinToString(" • ")
    .ifEmpty { null }

@Composable
internal fun episodeCountText(count: Int): String =
    pluralStringResource(Res.plurals.downloads_episodes_count, count, count)

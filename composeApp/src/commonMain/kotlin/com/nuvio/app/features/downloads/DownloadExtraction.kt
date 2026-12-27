package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchiveJobState

/**
 * Shows each running archive extraction on its finished download as if it were a download: Downloading, with the
 * unpacked bytes over the video size, flagged [DownloadItem.extracting]. Display only; the stored list is untouched.
 * Returns this very object when nothing is extracting, so users without archives pay nothing.
 */
internal fun DownloadsUiState.withExtraction(jobs: Map<String, ArchiveJobState>): DownloadsUiState {
    if (jobs.isEmpty()) return this
    var changed = false
    val shown = items.map { item ->
        val job = jobs[item.id]
        if (job != null && job.isRunning && item.status == DownloadStatus.Completed) {
            changed = true
            item.copy(
                status = DownloadStatus.Downloading,
                downloadedBytes = job.bytesDone.coerceAtLeast(0L),
                totalBytes = job.bytesTotal.takeIf { it > 0L },
                errorMessage = null,
                extracting = true,
            )
        } else {
            item
        }
    }
    return if (changed) copy(items = shown) else this
}

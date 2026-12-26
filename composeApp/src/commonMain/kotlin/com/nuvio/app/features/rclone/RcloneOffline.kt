package com.nuvio.app.features.rclone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** How a cloud file shows in the Discover list. */
internal enum class OfflineMark {
    /** Normal row. */
    Normal,

    /** No internet, but a finished download of this file plays instead. */
    LocalCopy,

    /** No internet and no local copy: dimmed, marked "Unavailable offline". */
    Unavailable,
}

/** Pure rules for browsing the index without internet. Browsing itself never needs the network: it reads the index. */
internal object RcloneOffline {
    fun mark(offline: Boolean, hasLocalCopy: Boolean): OfflineMark = when {
        !offline -> OfflineMark.Normal
        hasLocalCopy -> OfflineMark.LocalCopy
        else -> OfflineMark.Unavailable
    }

    /**
     * True when a finished download is this cloud file. A cloud download is recognised by its video id
     * ([RclonePaths.videoId]) or by the encoded file id ([RcloneItemRef.encode]) as video or parent id.
     */
    fun hasLocalCopy(items: List<DownloadItem>, remote: String, path: String): Boolean {
        val ids = setOf(RclonePaths.videoId(remote, path), RcloneItemRef(remote, path).encode())
        return items.any {
            it.status == DownloadStatus.Completed && it.localFileUri != null &&
                (it.videoId in ids || it.parentMetaId in ids)
        }
    }
}

/** Reads the connection and the Downloaded list once for a list of rows. */
internal class OfflineMarks(private val offline: Boolean, private val downloads: List<DownloadItem>) {
    fun of(hit: IndexHit): OfflineMark =
        if (!offline) OfflineMark.Normal else RcloneOffline.mark(true, RcloneOffline.hasLocalCopy(downloads, hit.remote, hit.path))
}

@Composable
internal fun rememberOfflineMarks(): OfflineMarks {
    remember { DownloadsRepository.ensureLoaded() }
    val network by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val offline = network.isOfflineLike
    return remember(offline, if (offline) downloads.items else null) {
        OfflineMarks(offline, if (offline) downloads.items else emptyList())
    }
}

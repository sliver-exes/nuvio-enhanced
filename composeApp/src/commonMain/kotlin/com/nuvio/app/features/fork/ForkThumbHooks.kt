package com.nuvio.app.fork

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.thumbs.cloudFile
import com.nuvio.app.features.thumbs.frameRecordFor
import com.nuvio.app.features.thumbs.frameSource
import com.nuvio.app.features.thumbs.rememberCloudFrame
import com.nuvio.app.features.thumbs.rememberVideoFrame

/**
 * Fork hooks for video-frame thumbnails: a still taken from the video stands in while a card or row has no artwork
 * (yet), and the real artwork replaces it the moment it loads. Upstream calls these on one line, marked
 * `// fork:thumbs:<name>`.
 */
internal object ForkThumbHooks {
    /** `// fork:thumbs:download` - the frame of a finished download, asked for only while [needed] (no artwork). */
    @Composable
    fun downloadFrame(item: DownloadItem?, needed: Boolean): String? {
        val source = item?.frameSource()
        return rememberVideoFrame(source?.key, source?.source, emptyMap(), enabled = needed && source != null)
    }

    /** `// fork:thumbs:cloud` - the frame of a cloud file card that has no poster. */
    @Composable
    fun cloudFrame(item: MetaPreview): String? {
        if (!RcloneItemRef.isRcloneId(item.id)) return null // every other card: nothing is composed for it
        return rememberCloudFrame(item.cloudFile(), enabled = item.poster == null)
    }

    /**
     * `// fork:thumbs:library-download` - the frame of a downloaded file for a poster card that has no poster (the
     * Library > Downloaded grid). Composes nothing for a card that has a poster or is a cloud file; reads the downloads
     * list, so a finished file or a found poster replaces it at once.
     */
    @Composable
    fun downloadedCardFrame(item: MetaPreview): String? {
        if (item.poster != null || RcloneItemRef.isRcloneId(item.id)) return null
        val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
        val record = remember(downloads.items, item.id) { downloads.items.frameRecordFor(item.id) }
        return downloadFrame(record, needed = true)
    }
}

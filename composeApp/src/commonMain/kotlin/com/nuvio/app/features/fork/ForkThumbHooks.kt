package com.nuvio.app.fork

import androidx.compose.runtime.Composable
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.thumbs.cloudFile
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
}

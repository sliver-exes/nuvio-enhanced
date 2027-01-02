package com.nuvio.app.features.thumbs

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.rclone.RcloneArchiveRows
import com.nuvio.app.features.rclone.RcloneCloudIds
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RcloneLibrary
import com.nuvio.app.features.rclone.RclonePaths
import com.nuvio.app.features.rclone.RclonePlaylistRefs
import kotlinx.coroutines.CancellationException

/** What a video frame is taken from, and the key its file is kept under. */
internal class FrameSource(val key: String, val source: String)

/** Where the frame of a download comes from: its finished file. A download still running, or a torrent, has no file to read yet. */
internal fun DownloadItem.frameSource(): FrameSource? {
    val uri = localFileUri?.takeIf { status == DownloadStatus.Completed && it.isNotBlank() } ?: return null
    return FrameSource(key = "dl:$id:$fileName", source = uri)
}

/**
 * The finished download a library card with no poster stands for (its content id is [contentId]): the newest one that
 * has a file to read, or null. The Downloaded grid draws a frame of it in place of the poster. // fork:hotfix451
 */
internal fun List<DownloadItem>.frameRecordFor(contentId: String): DownloadItem? =
    filter { it.contentId == contentId && it.frameSource() != null }.maxByOrNull { it.updatedAtEpochMs }

/** The rclone file a poster card stands for; null for a folder, an archive, a playlist or any other title. */
internal fun MetaPreview.cloudFile(): RcloneItemRef? {
    val ref = RcloneItemRef.parse(id) ?: return null
    if (RcloneCloudIds.isFolderId(id) || RclonePlaylistRefs.isPlaylist(ref)) return null
    if (RcloneArchiveRows.isArchive(RclonePaths.name(ref.path))) return null
    return ref
}

/**
 * The frame of a cloud file card: the file is read through rclone's local server, near its start. Cards ask only while
 * they are composed (on screen) and [enabled] (no artwork), two at a time (see [VideoFrames]); at most
 * [CLOUD_SESSION_LIMIT] cards per launch, so a long scroll never reads the whole cloud.
 */
@Composable
internal fun rememberCloudFrame(ref: RcloneItemRef?, enabled: Boolean): String? {
    var frame by remember(ref) { mutableStateOf<String?>(null) }
    LaunchedEffect(ref, enabled) {
        if (!enabled || ref == null || frame != null) return@LaunchedEffect
        val key = "rclone:${ref.remote}:${ref.path}"
        // A frame already on disk costs nothing; a new one costs reads from the cloud, so those are counted.
        frame = VideoFrames.cachedOffMain(key) ?: VideoFrames.frameFrom(key, remote = true, admit = CloudFrameBudget::take) {
            val playback = try {
                RcloneLibrary.playback(ref.remote, ref.path, knownSubtitleNames = emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            playback?.let { VideoFrameStore.Source(it.url, it.headers) }
        }
    }
    return frame
}

internal const val CLOUD_SESSION_LIMIT = 80

private object CloudFrameBudget {
    private var used = 0
    private val lock = SynchronizedObject()
    fun take(): Boolean = synchronized(lock) { if (used >= CLOUD_SESSION_LIMIT) false else { used++; true } }
}

package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchivePartNames
import com.nuvio.app.features.archive.ArchivePlanHandoff
import com.nuvio.app.features.archive.ArchiveStreamDownloads
import com.nuvio.app.fork.ForkDownloadHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.concurrent.Volatile

/**
 * Download handle for a link that may hold an archive. It looks inside (a few Range requests, or the plan the
 * picker stored), then either unpacks the video while downloading, or hands over to the ordinary downloader.
 * The download record is what survives the app closing: on the next launch the queue starts the item again,
 * which lands here, and the partial video on disk is continued ([ArchiveStreamDownloads]).
 */
internal class IosArchiveAwareHandle(
    request: DownloadPlatformRequest,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    private val onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
    private val onFailure: (message: String) -> Unit,
    private val onPaused: () -> Unit,
    private val startPlain: () -> DownloadsTaskHandle,
) : DownloadsTaskHandle {
    @Volatile
    private var cancelled = false

    @Volatile
    private var plain: DownloadsTaskHandle? = null

    @Volatile
    private var stream: ArchiveStreamDownloads.Handle? = null

    init {
        val item = request.item
        scope.launch {
            val plan = runCatching { ArchiveStreamDownloads.detect(item.id, item.sourceUrl, item.sourceHeaders) }.getOrNull()
            if (cancelled) return@launch
            if (plan == null && ArchivePartNames.isArchiveMode(request.destinationFileName)) {
                // It started as an archive download; the partial video must not be continued as a plain file.
                onFailure("Could not read the archive. Try again when the connection is back.")
                return@launch
            }
            // fork:dl:zip-gate: with room for the archive and its video the zip downloads like any file (fast, then unpacked);
            // a plan the picker chose, or an archive download already under way, keeps unpacking while it downloads.
            val chosen = ArchivePlanHandoff.get(item.id) != null || ArchivePartNames.isArchiveMode(request.destinationFileName)
            val fits = plan != null && !chosen && runCatching {
                val stats = DownloadsStoragePlatform.getDeviceStorageStats()
                val free = stats.freeBytes.takeIf { stats.totalBytes > 0L }
                !ForkDownloadHooks.zipNeedsStreaming(free, plan.archiveLength, plan.videoSize)
            }.getOrDefault(false)
            if (plan == null || fits) {
                // Not an archive of one video: the ordinary downloader, started where it always starts.
                dispatch_async(dispatch_get_main_queue()) {
                    if (!cancelled) plain = startPlain()
                }
                return@launch
            }
            val near = withDownloadsDirectory { directory -> "$directory/${request.destinationFileName}" }
            stream = ArchiveStreamDownloads.start(
                downloadId = item.id,
                title = item.title,
                url = item.sourceUrl,
                headers = item.sourceHeaders,
                plan = plan,
                outputNear = near,
                savedName = request.destinationFileName,
                onProgress = { done, total -> onProgress(done, total) },
                onSuccess = { uri, bytes -> onSuccess(uri, bytes) },
                onFailure = onFailure,
                onPaused = onPaused,
            )
        }
    }

    override fun cancel() {
        cancelled = true
        stream?.cancel()
        plain?.cancel()
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipSession
import com.nuvio.app.features.downloads.DownloadSpeedStore
import com.nuvio.app.features.downloads.DownloadsClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile

internal enum class ArchiveJobPhase { Preparing, Extracting, Done, Failed, Cancelled }

internal data class ArchiveJobState(
    val downloadId: String,
    val title: String,
    val phase: ArchiveJobPhase,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val speedBytesPerSecond: Long = 0L,
    val error: String? = null,
    val crcFailed: Boolean = false,
) {
    val fraction: Float get() = if (bytesTotal > 0L) (bytesDone.toDouble() / bytesTotal).toFloat().coerceIn(0f, 1f) else 0f
    val isRunning: Boolean get() = phase == ArchiveJobPhase.Preparing || phase == ArchiveJobPhase.Extracting
}

/** The unpacked video; passed to [ArchiveExtractRequest.onExtracted] once it is in place and verified. */
internal class ExtractedVideo(val uri: String, val fileName: String, val bytes: Long)

internal class ArchiveExtractRequest(
    val downloadId: String,
    val title: String,
    val archiveUri: String,
    /** Called with the verified video before the archive is deleted: repoint the download record here. */
    val onExtracted: (ExtractedVideo) -> Unit,
    /** Called once at the end with the final state (Done, Failed or Cancelled). */
    val onFinished: (ArchiveJobState) -> Unit = {},
)

/**
 * Extract-to-play jobs. One job per download; they run on worker threads in the app process, hold the
 * notification and can be cancelled. The archive is touched only after the video was written, committed and
 * its CRC matched; every other ending removes the partial video and leaves the archive alone.
 */
internal object ArchiveJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = SynchronizedObject()
    private val flags = HashMap<String, CancelFlag>()
    private val _states = MutableStateFlow<Map<String, ArchiveJobState>>(emptyMap())
    val states: StateFlow<Map<String, ArchiveJobState>> = _states.asStateFlow()

    private class CancelFlag {
        @Volatile
        var cancelled = false
    }

    fun isRunning(downloadId: String): Boolean = _states.value[downloadId]?.isRunning == true

    fun cancel(downloadId: String) {
        synchronized(lock) { flags[downloadId] }?.cancelled = true
    }

    /** Starts the job; false when this download already has one running. */
    fun start(request: ArchiveExtractRequest): Boolean {
        val flag = CancelFlag()
        synchronized(lock) {
            if (flags.containsKey(request.downloadId)) return false
            flags[request.downloadId] = flag
        }
        publish(ArchiveJobState(request.downloadId, request.title, ArchiveJobPhase.Preparing))
        scope.launch {
            val finalState = try {
                run(request, flag)
            } catch (error: Throwable) {
                ArchiveJobState(
                    request.downloadId, request.title, ArchiveJobPhase.Failed,
                    error = error.message ?: "Extraction failed",
                )
            }
            synchronized(lock) { flags.remove(request.downloadId) }
            DownloadSpeedStore.tracker.forget(speedKey(request.downloadId))
            publish(finalState)
            ArchivePlatform.notifyProgress(
                request.downloadId, request.title, finalState.bytesDone, finalState.bytesTotal, 0L,
                when (finalState.phase) {
                    ArchiveJobPhase.Done -> ArchiveNotifyState.Done
                    ArchiveJobPhase.Cancelled -> ArchiveNotifyState.Cancelled
                    else -> ArchiveNotifyState.Failed
                },
            )
            runCatching { request.onFinished(finalState) }
        }
        return true
    }

    /** Forgets a finished job's state (after the UI showed it). */
    fun clear(downloadId: String) {
        _states.update { it - downloadId }
    }

    private fun speedKey(downloadId: String) = "extract:$downloadId"

    private fun publish(state: ArchiveJobState) {
        _states.update { it + (state.downloadId to state) }
    }

    private fun run(request: ArchiveExtractRequest, flag: CancelFlag): ArchiveJobState {
        val id = request.downloadId
        fun failed(message: String, crc: Boolean = false) =
            ArchiveJobState(id, request.title, ArchiveJobPhase.Failed, error = message, crcFailed = crc)

        val source = ArchivePlatform.openLocalSource(request.archiveUri) ?: return failed("Could not open the archive")
        var output: ArchiveOutput? = null
        try {
            val peek = try {
                peekZip(source)
            } catch (error: ArchiveException) {
                return failed(error.message ?: "Not a readable zip archive")
            }
            val plan = peek.video ?: return failed("The archive does not hold exactly one video")
            val space = checkExtractSpace(plan.videoSize, ArchivePlatform.freeBytesNear(request.archiveUri))
            if (space is SpaceVerdict.Short) {
                return failed("Not enough free storage: needs ${space.needBytes / (1024 * 1024)} MB, ${space.freeBytes / (1024 * 1024)} MB free")
            }
            val outName = nameForInnerVideo(ArchivePlatform.fileName(request.archiveUri), plan.entryName)
            output = ArchivePlatform.createOutput(request.archiveUri, outName)
                ?: return failed("Could not create the video file next to the archive")
            val session = ZipSession(source, peek.directory)
            val entry = session.listing.entries[plan.entryIndex]
            var lastPost = 0L
            publish(ArchiveJobState(id, request.title, ArchiveJobPhase.Extracting, 0L, plan.videoSize))
            val result = session.extract(entry, output, ArchiveCancel { flag.cancelled }) { progress ->
                val now = DownloadsClock.nowEpochMs()
                if (now - lastPost >= 1_000L) {
                    lastPost = now
                    DownloadSpeedStore.tracker.record(speedKey(id), progress.bytesDone, now)
                    val speed = DownloadSpeedStore.tracker.speeds[speedKey(id)] ?: 0L
                    publish(ArchiveJobState(id, request.title, ArchiveJobPhase.Extracting, progress.bytesDone, plan.videoSize, speed))
                    ArchivePlatform.notifyProgress(
                        id, request.title, progress.bytesDone, plan.videoSize, speed, ArchiveNotifyState.Running,
                    )
                }
            }
            return when (result) {
                is ExtractResult.Success -> {
                    val uri = output.commit()
                    output = null
                    request.onExtracted(ExtractedVideo(uri, outName, result.bytesWritten))
                    if (ArchiveSettings.current().shouldDelete(source.length)) {
                        ArchivePlatform.deleteFile(request.archiveUri)
                    }
                    ArchiveJobState(id, request.title, ArchiveJobPhase.Done, result.bytesWritten, plan.videoSize)
                }
                is ExtractResult.CrcMismatch -> failed("Checksum mismatch", crc = true)
                is ExtractResult.Cancelled -> ArchiveJobState(id, request.title, ArchiveJobPhase.Cancelled)
                is ExtractResult.PasswordRequired -> failed("The archive is password protected")
                is ExtractResult.Unsupported -> failed(result.reason)
                is ExtractResult.Failed -> failed(result.message)
            }
        } finally {
            output?.abort()
            source.close()
        }
    }
}

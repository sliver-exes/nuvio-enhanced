package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlin.concurrent.Volatile

/**
 * The plan a picker (Part C) stores for a download that fetches one entry of an archive; the schedulers read it
 * (one type for both: the picker calls [put], the Android and iOS downloaders call [get]).
 */
internal object ArchivePlanHandoff {
    private val json = Json { ignoreUnknownKeys = true }

    private fun key(id: String) = "archive_entry_plan_$id"

    fun put(downloadId: String, plan: ArchiveVideoPlan) {
        DownloadsSettingsStorage.saveString(key(downloadId), json.encodeToString(ArchiveVideoPlan.serializer(), plan))
    }

    fun get(downloadId: String): ArchiveVideoPlan? =
        DownloadsSettingsStorage.loadString(key(downloadId))?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { json.decodeFromString<ArchiveVideoPlan>(it) }.getOrNull() }

    fun clear(downloadId: String) = DownloadsSettingsStorage.saveString(key(downloadId), "")
}

/**
 * Download-time unpack through the extractor registry: the archive is read by Range requests, decoded as it
 * arrives, and only the video is written, so the archive is never stored. Used by iOS for every archive
 * download and by Android for formats other than zip (zip has its own faster path, with parallel connections).
 * Resume restarts the decoder and skips the bytes already on disk (costs bandwidth, not space) when the
 * extractor can; a CRC mismatch removes the file.
 */
internal object ArchiveStreamDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = SynchronizedObject()
    private var running = 0

    fun runningCount(): Int = synchronized(lock) { running }

    /** Handle of one running download; [cancel] stops it and keeps the partial video for a later resume. */
    class Handle internal constructor() {
        @Volatile
        internal var cancelled = false
        fun cancel() {
            cancelled = true
        }
    }

    /**
     * Whether a download of [url] is looked at before it starts. Archives are found by their bytes, never by the
     * link: every http(s) download gets one tiny Range probe (the first 8 KB, plus a zip's tail when it is one);
     * only our own loopback links skip it. A probe that fails leaves the download on the ordinary path.
     */
    fun worthDetecting(downloadId: String, url: String, savedName: String, downloadedBytes: Long): Boolean =
        ArchivePlanHandoff.get(downloadId) != null ||
            ArchivePartNames.isArchiveMode(savedName) ||
            // A plain download that already wrote bytes never switches mode, as on Android.
            (downloadedBytes <= 0L && !ArchiveStreamGate.isOwnLoopback(url))

    /**
     * Plan for [url]: the stored one, or a peek through a few Range requests. Blocking; call off the main thread.
     * Null when the link is not an archive of exactly one readable video (it then downloads as it is).
     */
    fun detect(downloadId: String, url: String, headers: Map<String, String>): ArchiveVideoPlan? {
        ArchivePlanHandoff.get(downloadId)?.let { return it }
        // One retry: a dropped probe must not turn an archive into a whole-archive download.
        repeat(2) {
            val source = ArchivePlatform.openRemoteSource(url, headers) ?: return@repeat
            try {
                return peekVideoPlan(source)
            } catch (_: Throwable) {
                // try again once
            } finally {
                source.close()
            }
        }
        return null
    }

    /**
     * Starts decoding [plan]'s entry from [url] into a file named after [savedName] in the folder of [outputNear].
     * [onProgress] gets (bytes of video written, video size); [onSuccess] the committed file's uri and size.
     */
    fun start(
        downloadId: String,
        title: String,
        url: String,
        headers: Map<String, String>,
        plan: ArchiveVideoPlan,
        outputNear: String,
        savedName: String,
        onProgress: (Long, Long) -> Unit,
        onSuccess: (uri: String, bytes: Long) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): Handle {
        val handle = Handle()
        synchronized(lock) { running++ }
        ArchiveBackground.schedule()
        scope.launch {
            try {
                run(downloadId, title, url, headers, plan, outputNear, savedName, handle, onProgress, onSuccess, onFailure, onPaused)
            } catch (error: Throwable) {
                if (handle.cancelled) onPaused() else onFailure(error.message ?: "Download failed")
            } finally {
                synchronized(lock) { running-- }
            }
        }
        return handle
    }

    private fun run(
        downloadId: String,
        title: String,
        url: String,
        headers: Map<String, String>,
        plan: ArchiveVideoPlan,
        outputNear: String,
        savedName: String,
        handle: Handle,
        onProgress: (Long, Long) -> Unit,
        onSuccess: (String, Long) -> Unit,
        onFailure: (String) -> Unit,
        onPaused: () -> Unit,
    ) {
        val source = ArchivePlatform.openRemoteSource(url, headers)
        if (source == null) {
            onFailure("The server does not support partial downloads")
            return
        }
        var output: ArchiveOutput? = null
        var keep = true
        try {
            val size = plan.videoSize
            val name = nameForInnerVideo(savedName, plan.entryName)
            val out = ArchivePlatform.createOutput(outputNear, name)
            if (out == null) {
                onFailure("Could not create the video file")
                return
            }
            output = out
            ArchivePartNames.remember(savedName, plan.entryName)
            val space = checkExtractSpace((size - out.length).coerceAtLeast(0L), ArchivePlatform.freeBytesNear(outputNear))
            if (space is SpaceVerdict.Short) {
                onFailure("Not enough free storage: needs ${space.needBytes / (1024 * 1024)} MB, ${space.freeBytes / (1024 * 1024)} MB free")
                return
            }
            onProgress(out.length, size)
            val outcome = ArchiveEntryFetch.run(
                source = source,
                location = SegmentSource.Remote(url, headers),
                displayName = savedName,
                plan = plan,
                output = out,
                cancel = ArchiveCancel { handle.cancelled },
            ) { done -> onProgress(done, size) }
            when (val result = outcome.result) {
                is ExtractResult.Success -> {
                    val uri = out.commit()
                    output = null
                    ArchivePartNames.forget(savedName)
                    onProgress(size, size)
                    onSuccess(uri, result.bytesWritten)
                }
                is ExtractResult.Cancelled -> onPaused()
                is ExtractResult.CrcMismatch -> {
                    keep = false
                    ArchivePartNames.forget(savedName)
                    onFailure("The downloaded video did not match the archive's checksum.")
                }
                is ExtractResult.PasswordRequired -> onFailure("The archive is password protected")
                is ExtractResult.Unsupported -> onFailure(result.reason)
                is ExtractResult.Failed -> onFailure(result.message)
            }
        } finally {
            // A pause or a dropped connection keeps the partial video; only a failed checksum removes it.
            if (keep) output?.release() else output?.abort()
            source.close()
        }
    }
}

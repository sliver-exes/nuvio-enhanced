package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

/** Lets a progress callback through at most once per interval, so views and notifications are not flooded. */
internal class ExtractProgressThrottle(private val intervalMs: Long = 1_000L) {
    private var lastPostMs: Long? = null

    fun shouldPost(nowMs: Long): Boolean {
        val last = lastPostMs
        if (last != null && nowMs >= last && nowMs - last < intervalMs) return false
        lastPostMs = nowMs
        return true
    }
}

/** The archive goes only after the record was repointed (adopted) at a video that is not the archive itself. */
internal fun shouldDeleteArchive(adopted: Boolean, videoUri: String, archiveUri: String, deleteSetting: Boolean): Boolean =
    adopted && videoUri != archiveUri && deleteSetting

/** The files a job wrote, among the files of the archive's own folder: the video by its name and its ".part"; never the archive or a file another record owns. */
internal fun jobOutputsToRemove(siblings: List<SiblingFile>, outName: String, archiveUri: String, ownedUris: Set<String>): List<SiblingFile> =
    siblings.filter { (it.name == outName || it.name == "$outName.part") && it.uri != archiveUri && it.uri !in ownedUris }

/** A video found under the chosen name is the finished one only when it has the entry's full size. */
internal fun isCommittedVideo(foundLength: Long?, entrySize: Long): Boolean = foundLength != null && foundLength == entrySize

/** The unpacked video; passed to [ArchiveExtractRequest.onExtracted] once it is in place and verified. */
internal class ExtractedVideo(val uri: String, val fileName: String, val bytes: Long)

internal class ArchiveExtractRequest(
    val downloadId: String,
    val title: String,
    val archiveUri: String,
    /** Entry to unpack; null = the archive's single video. */
    val entryIndex: Int? = null,
    /** Called with the verified video before the archive is deleted: repoint the download record here; false when no record took it. */
    val onExtracted: (ExtractedVideo) -> Boolean,
    /** The profile that owns the download record. */
    val profileId: Int = 0,
    /** Name chosen for the video by an earlier run of this job (a resume reuses it); null = choose one. */
    val outName: String? = null,
    /** True when the download record no longer points at the archive: the unpack finished before the app was killed. */
    val alreadyExtracted: () -> Boolean = { false },
    /** Called once at the end with the final state (Done, Failed or Cancelled). */
    val onFinished: (ArchiveJobState) -> Unit = {},
)

/** What is kept on disk about a running extraction, so it can start again after the app was closed. */
@Serializable
internal data class PersistedArchiveJob(
    val downloadId: String,
    val title: String,
    val archiveUri: String,
    val entryIndex: Int? = null,
    /** The video's file name, once chosen: a resumed job finds a video it already committed by it. */
    val outName: String? = null,
    /** The profile whose list holds the download record. */
    val profileId: Int? = null,
)

/** Pending extractions, one JSON list under one settings key. Written at start, removed at any final state. */
internal object ArchiveJobStore {
    private const val KEY = "archive_pending_jobs"
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = SynchronizedObject()

    fun all(): List<PersistedArchiveJob> = synchronized(lock) { read() }

    fun add(job: PersistedArchiveJob) = synchronized(lock) {
        write(read().filterNot { it.downloadId == job.downloadId } + job)
    }

    fun setOutName(downloadId: String, outName: String) = synchronized(lock) {
        val current = read()
        if (current.any { it.downloadId == downloadId && it.outName != outName }) {
            write(current.map { if (it.downloadId == downloadId) it.copy(outName = outName) else it })
        }
    }

    fun remove(downloadId: String) = synchronized(lock) {
        val current = read()
        if (current.any { it.downloadId == downloadId }) write(current.filterNot { it.downloadId == downloadId })
    }

    private fun read(): List<PersistedArchiveJob> =
        DownloadsSettingsStorage.loadString(KEY)?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { json.decodeFromString<List<PersistedArchiveJob>>(it) }.getOrNull() }
            .orEmpty()

    private fun write(jobs: List<PersistedArchiveJob>) =
        DownloadsSettingsStorage.saveString(KEY, if (jobs.isEmpty()) "" else json.encodeToString(jobs))
}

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

        /** Stopped by the system, not the user: the stored job and the partial video stay for the next run. */
        @Volatile
        var keepForResume = false

        /** The user deleted the download: whatever this job wrote is removed, nothing is kept. */
        @Volatile
        var discarded = false
    }

    fun isRunning(downloadId: String): Boolean = _states.value[downloadId]?.isRunning == true

    /** Number of extractions running now (the iOS background task waits for zero). */
    fun runningCount(): Int = synchronized(lock) { flags.size }

    /**
     * Starts again the extractions that were running when the app closed. The partial video next to the archive
     * is still there, so each one continues (zip) or restarts (formats that cannot resume). Safe to call often.
     */
    fun resumePending() {
        for (job in ArchiveJobStore.all()) {
            if (isRunning(job.downloadId)) continue
            val owner = job.profileId ?: ProfileRepository.activeProfileId
            if (!DownloadsRepository.hasRecord(owner, job.downloadId)) {
                // The profile or the download is gone: nothing can adopt a video, so the job ends; the files stay as they are.
                InAppLogger.info("Archive/ArchiveJobs", "Dropping stored unpack ${job.downloadId}: no record in profile $owner")
                ArchiveJobStore.remove(job.downloadId)
                continue
            }
            start(
                ArchiveExtractRequest(
                    downloadId = job.downloadId,
                    title = job.title,
                    archiveUri = job.archiveUri,
                    entryIndex = job.entryIndex,
                    profileId = owner,
                    onExtracted = { video -> DownloadsRepository.repointToExtractedVideo(job.downloadId, video, owner) },
                    outName = job.outName,
                    alreadyExtracted = {
                        DownloadsRepository.downloadById(job.downloadId)?.localFileUri
                            ?.let { it != job.archiveUri } == true
                    },
                ),
            )
        }
    }

    /**
     * The user deleted the download: stops its job, removes the video that job created (the file named [PersistedArchiveJob.outName]
     * in the archive's own folder, never the archive and never a file another record owns), its ".part", and the stored job.
     */
    fun discard(downloadId: String, ownedUris: Set<String>) {
        val running = synchronized(lock) { flags[downloadId] }
        running?.discarded = true
        running?.cancelled = true
        val job = ArchiveJobStore.all().firstOrNull { it.downloadId == downloadId }
        ArchiveJobStore.remove(downloadId)
        val name = job?.outName ?: return
        val siblings = ArchivePlatform.listSiblings(job.archiveUri) ?: return
        jobOutputsToRemove(siblings, name, job.archiveUri, ownedUris).forEach { ArchivePlatform.deleteFile(it.uri) }
    }

    fun cancel(downloadId: String) {
        synchronized(lock) { flags[downloadId] }?.cancelled = true
        // A job that waits for its record (nothing running) is dropped too.
        if (!isRunning(downloadId)) ArchiveJobStore.remove(downloadId)
    }

    /** Stops every running job but keeps what is stored, so [resumePending] continues them later. */
    fun suspendAll() {
        synchronized(lock) { flags.values.toList() }.forEach {
            it.keepForResume = true
            it.cancelled = true
        }
    }

    /** The job the foreground notification shows: a running one, else the first stored one. */
    fun primary(): Pair<String, String>? =
        _states.value.values.firstOrNull { it.isRunning }?.let { it.downloadId to it.title }
            ?: ArchiveJobStore.all().firstOrNull()?.let { it.downloadId to it.title }

    /** Starts the job; false when this download already has one running. */
    fun start(request: ArchiveExtractRequest): Boolean {
        val flag = CancelFlag()
        synchronized(lock) {
            if (flags.containsKey(request.downloadId)) return false
            flags[request.downloadId] = flag
        }
        ArchiveJobStore.add(PersistedArchiveJob(request.downloadId, request.title, request.archiveUri, request.entryIndex, profileId = request.profileId))
        ArchiveBackground.schedule()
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
            // A cancel by the user or a final result ends the job for good; only a killed process leaves it stored.
            if (!flag.keepForResume) ArchiveJobStore.remove(request.downloadId)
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

    /** The speed is kept under the download's own id, where every download view looks for it. */
    private fun speedKey(downloadId: String) = downloadId

    private fun publish(state: ArchiveJobState) {
        _states.update { it + (state.downloadId to state) }
        DownloadsRepository.onExtractionChanged()
    }

    private fun localLength(uri: String): Long? =
        ArchivePlatform.openLocalSource(uri)?.let { file -> try { file.length } finally { file.close() } }

    /** Repoints the record at [video], then deletes the archive (only the archive, and only when it is not the video). */
    private fun finish(request: ArchiveExtractRequest, source: ArchiveByteSource, video: ExtractedVideo, flag: CancelFlag): Boolean {
        val adopted = request.onExtracted(video)
        if (!adopted && flag.discarded) {
            // The download was deleted by the user while this ran: the video this job created goes.
            ArchivePlatform.deleteFile(video.uri)
        } else if (!adopted) {
            // No record took the video: both files stay and the job stays stored, to finish when its record is found.
            flag.keepForResume = true
        } else if (shouldDeleteArchive(true, video.uri, request.archiveUri, ArchiveSettings.current().shouldDelete(source.length))) {
            ArchivePlatform.deleteFile(request.archiveUri)
        }
        return adopted
    }

    private fun run(request: ArchiveExtractRequest, flag: CancelFlag): ArchiveJobState {
        val id = request.downloadId
        fun failed(message: String, crc: Boolean = false) =
            ArchiveJobState(id, request.title, ArchiveJobPhase.Failed, error = message, crcFailed = crc)

        val source = ArchivePlatform.openLocalSource(request.archiveUri)
            ?: return if (request.alreadyExtracted()) {
                // Killed after the archive was deleted: the video was already in place and the record repointed.
                ArchiveJobState(id, request.title, ArchiveJobPhase.Done)
            } else {
                failed("Could not open the archive")
            }
        var output: ArchiveOutput? = null
        try {
            val session = try {
                ArchiveExtractors.open(source)
            } catch (error: ArchiveException) {
                return failed(error.message ?: "Not a readable archive")
            } ?: return failed("Not a supported archive")
            val entry = request.entryIndex?.let { session.listing.entries.getOrNull(it) }
                ?: singleVideoEntry(session.listing.entries)
                ?: return failed("The archive does not hold exactly one video")
            val videoSize = entry.uncompressedSize
            val space = checkExtractSpace(videoSize, ArchivePlatform.freeBytesNear(request.archiveUri))
            if (space is SpaceVerdict.Short) {
                return failed("Not enough free storage: needs ${space.needBytes / (1024 * 1024)} MB, ${space.freeBytes / (1024 * 1024)} MB free")
            }
            val archiveName = ArchivePlatform.fileName(request.archiveUri)
            val outName = request.outName ?: uniqueExtractedName(archiveName, entry.path) {
                ArchivePlatform.findSibling(request.archiveUri, it) != null
            }
            ArchiveJobStore.setOutName(id, outName)
            if (request.outName != null) {
                // Killed between the commit and the repoint: that video is complete, so finish instead of unpacking again.
                val done = ArchivePlatform.findSibling(request.archiveUri, outName)
                if (done != null && isCommittedVideo(localLength(done), videoSize)) {
                    finish(request, source, ExtractedVideo(done, ArchivePlatform.fileName(done).ifBlank { outName }, videoSize), flag)
                    return ArchiveJobState(id, request.title, ArchiveJobPhase.Done, videoSize, videoSize)
                }
            }
            output = ArchivePlatform.createOutput(request.archiveUri, outName)
                ?: return failed("Could not create the video file next to the archive")
            val throttle = ExtractProgressThrottle()
            publish(ArchiveJobState(id, request.title, ArchiveJobPhase.Extracting, 0L, videoSize))
            val result = session.extract(entry, output, ArchiveCancel { flag.cancelled }) { progress ->
                val now = DownloadsClock.nowEpochMs()
                if (throttle.shouldPost(now)) {
                    DownloadSpeedStore.tracker.record(speedKey(id), progress.bytesDone, now)
                    val speed = DownloadSpeedStore.tracker.speeds[speedKey(id)] ?: 0L
                    publish(ArchiveJobState(id, request.title, ArchiveJobPhase.Extracting, progress.bytesDone, videoSize, speed))
                    ArchivePlatform.notifyProgress(
                        id, request.title, progress.bytesDone, videoSize, speed, ArchiveNotifyState.Running,
                    )
                }
            }
            return when (result) {
                is ExtractResult.Success -> {
                    val uri = output.commit()
                    output = null
                    finish(request, source, ExtractedVideo(uri, ArchivePlatform.fileName(uri).ifBlank { outName }, result.bytesWritten), flag)
                    ArchiveJobState(id, request.title, ArchiveJobPhase.Done, result.bytesWritten, videoSize)
                }
                is ExtractResult.CrcMismatch -> failed("Checksum mismatch", crc = true)
                is ExtractResult.Cancelled -> ArchiveJobState(id, request.title, ArchiveJobPhase.Cancelled)
                is ExtractResult.PasswordRequired -> failed("The archive is password protected")
                is ExtractResult.Unsupported -> failed(result.reason)
                is ExtractResult.Failed -> failed(result.message)
            }
        } finally {
            if (flag.keepForResume) output?.release() else output?.abort()
            source.close()
        }
    }
}

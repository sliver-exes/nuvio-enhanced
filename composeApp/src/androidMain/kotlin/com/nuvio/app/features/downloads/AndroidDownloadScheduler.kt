package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import com.nuvio.app.fork.ForkDownloadHooks
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.Build
import android.os.PersistableBundle
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nuvio.app.core.logging.loggingExceptionHandler
import com.nuvio.app.features.archive.ArchiveVideoPlan
import com.nuvio.app.features.archive.ArchivePlanHandoff
import com.nuvio.app.features.archive.isArchiveUrl
import com.nuvio.app.features.archive.nameForInnerVideo
import com.nuvio.app.features.p2p.downloadDiskNeedBytes
import com.nuvio.app.features.player.PlaybackNetworkState
import com.nuvio.app.features.rclone.RcloneDownloads
import com.nuvio.app.features.p2p.hasRoomFor
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

internal class AndroidDownloadScheduler(val context: Context) {
    val store = AndroidDownloadStore(File(context.filesDir, "download-transfers"))
    val directory = File(context.filesDir, "downloads")
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + loggingExceptionHandler("Downloads"))

    init {
        AndroidDownloadExport.initialize(context)
    }

    fun enqueue(item: DownloadItem): AndroidDownloadTransfer {
        val previous = store.get(item.fileName)
        val exportTreeUri = DownloadsSettingsRepository.run {
            ensureLoaded()
            downloadLocationUri.value
        }?.takeIf { it.isNotBlank() }
        val adoptedFrom = item.resumeFromFileName?.takeIf { it != item.fileName }?.let(store::get)
        val transfer = store.begin(item, exportTreeUri, adoptedFrom, ::completedFileExists)
        if (transfer.item.status == DownloadStatus.Completed) return transfer
        adoptedFrom?.let { old ->
            // Only the record goes; its partial file is renamed for the new transfer when that starts.
            cancelScheduled(old)
            store.remove(old.item.fileName)
            DownloadsLiveStatusPlatform.removeNotification(old.item.id)
        }
        previous?.takeIf { it.item.id == item.id }?.partialDocumentUri
            ?.takeIf { it != transfer.partialDocumentUri }
            ?.let { stale -> cleanupScope.launch { AndroidDownloadExport.delete(stale) } }
        val existing = previous?.generation == transfer.generation
        if (existing && Build.VERSION.SDK_INT >= 34) return transfer
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                check(jobScheduler().schedule(buildJob(transfer)) == JobScheduler.RESULT_SUCCESS) {
                    "Android could not start the download. Open the app and try again."
                }
            } else {
                val work = OneTimeWorkRequestBuilder<DownloadsTransferWorker>()
                    .setInputData(workDataOf(FILE_NAME to item.fileName, GENERATION to transfer.generation))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(if (mobileDataAllowed()) NetworkType.CONNECTED else NetworkType.UNMETERED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(transfer), if (existing) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, work,
                )
                operation.result.addListener({
                    try {
                        operation.result.get()
                    } catch (error: Exception) {
                        fail(transfer, error)
                        notifyCurrent(item.fileName)
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (error: Exception) {
            if (Build.VERSION.SDK_INT >= 34) {
                store.update(item.fileName, transfer.generation) {
                    it.copy(item = it.item.copy(status = DownloadStatus.Queued, errorMessage = null))
                }
                cancelScheduled(transfer)
                Log.w(TAG, "Download is queued until the app returns to foreground", error)
            } else {
                fail(transfer, error)
            }
        }
        return store.get(item.fileName) ?: transfer
    }

    private fun completedFileExists(uri: String): Boolean =
        if (AndroidDownloadExport.isContentUri(uri)) AndroidDownloadExport.exists(uri)
        else uri.toLocalFileOrNull()?.isFile == true

    /**
     * Removes what no download owns: transfer records of items that are gone and ".part" files named after no item.
     * Only the files this app writes for a transfer are touched; finished downloads never are. [items] are the
     * items of every profile.
     */
    fun sweepOrphans(
        items: List<DownloadItem>,
        nowMs: Long = System.currentTimeMillis(),
        graceMs: Long = SWEEP_GRACE_MS,
    ) {
        // A file replaced by a re-download is still owned (and playable) until the new one finishes.
        val owned = items + items.mapNotNull { it.replaces }
        val ids = owned.mapTo(HashSet()) { it.id }
        val names = owned.flatMapTo(HashSet()) { listOfNotNull(it.fileName, it.resumeFromFileName) }
        // Newly created files and the ones a running transfer writes are never swept.
        fun inUse(fileName: String) = lock(fileName).isLocked
        store.transfers.value.values
            .filter { it.item.id !in ids && nowMs - it.item.updatedAtEpochMs >= graceMs && !inUse(it.item.fileName) }
            .forEach { orphan ->
            File(directory, "${orphan.item.fileName}.part").delete()
            orphan.partialDocumentUri?.let(AndroidDownloadExport::delete)
            remove(orphan.item.fileName)
        }
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".part") && nowMs - it.lastModified() >= graceMs }
            .filter { it.name.removeSuffix(".part").let { base -> base !in names && store.get(base) == null && !inUse(base) } }
            .forEach { it.delete() }
    }

    @RequiresApi(34)
    internal fun buildJob(transfer: AndroidDownloadTransfer): JobInfo =
        JobInfo.Builder(transfer.jobId, ComponentName(context, DownloadsTransferJobService::class.java))
            .setUserInitiated(true)
            // Matches DownloadNetworkGuard's unmetered rule, so the queue and the OS agree.
            .setRequiredNetworkType(if (mobileDataAllowed()) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
            .setEstimatedNetworkBytes(transfer.item.totalBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), 0L)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setExtras(PersistableBundle().apply {
                putString(FILE_NAME, transfer.item.fileName)
                putString(GENERATION, transfer.generation)
            })
            .build()

    private fun mobileDataAllowed(): Boolean {
        DownloadsSettingsRepository.ensureLoaded()
        return DownloadsSettingsRepository.allowMobileDataDownloads.value
    }

    @RequiresApi(34)
    private fun jobScheduler(): JobScheduler =
        context.getSystemService(JobScheduler::class.java).forNamespace(JOB_NAMESPACE)

    fun restore(item: DownloadItem): DownloadItem {
        // A finished record is final. The transfer kept under the same file name is the old download of an
        // archive; after an unpack the record points at the video, and the transfer still points at the deleted archive.
        if (item.status == DownloadStatus.Completed) return item
        var transfer = store.get(item.fileName)?.takeIf { it.item.id == item.id }
            ?: return if (item.status == DownloadStatus.Downloading) {
                item.copy(status = DownloadStatus.Queued, errorMessage = null)
            } else item
        if (transfer.item.status == DownloadStatus.Downloading && Build.VERSION.SDK_INT >= 34 &&
            jobScheduler().getPendingJob(transfer.jobId) == null) {
            reschedule(item.fileName)
            transfer = store.get(item.fileName) ?: transfer
        }
        return if (item.status == DownloadStatus.Queued) item else transfer.item
    }

    fun reschedule(fileName: String) {
        val transfer = store.get(fileName) ?: return
        if (transfer.item.status != DownloadStatus.Downloading) return
        val scheduled = if (Build.VERSION.SDK_INT >= 34) {
            try {
                jobScheduler().schedule(buildJob(transfer)) == JobScheduler.RESULT_SUCCESS
            } catch (error: Exception) {
                Log.w(TAG, "Could not reschedule download $fileName", error)
                false
            }
        } else false
        if (!scheduled) pause(fileName)
    }

    fun pause(fileName: String) {
        val transfer = store.get(fileName) ?: return
        if (transfer.item.status != DownloadStatus.Downloading) return
        val paused = store.update(fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null))
        }
        cancelScheduled(transfer)
        paused?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    fun remove(fileName: String) {
        val transfer = store.get(fileName)
        store.remove(fileName)
        transfer?.let(::cancelScheduled)
        transfer?.let { DownloadsLiveStatusPlatform.removeNotification(it.item.id) }
        cleanupScope.launch {
            lock(fileName).withLock {
                if (store.get(fileName) == null) {
                    File(directory, "$fileName.part").delete()
                    transfer?.partialDocumentUri?.let(AndroidDownloadExport::delete)
                    DownloadSubtitleStorage(File(directory, fileName).toURI().toString()).remove()
                }
            }
        }
    }

    fun clearUnfinishedTransfers() {
        store.transfers.value.values
            .filter { it.item.status != DownloadStatus.Completed }
            .map { it.item.fileName }
            .forEach(::remove)
    }

    private fun cancelScheduled(transfer: AndroidDownloadTransfer) {
        if (Build.VERSION.SDK_INT >= 34) jobScheduler().cancel(transfer.jobId)
        else WorkManager.getInstance(context).cancelUniqueWork(workName(transfer))
    }

    suspend fun execute(
        transfer: AndroidDownloadTransfer,
        network: Network? = null,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = lock(transfer.item.fileName).withLock {
        val fileName = transfer.item.fileName
        if (!isActive(transfer)) return@withLock false
        val destination = File(directory, fileName)
        // A torrent or a cloud (rclone serve) file is read from a server on localhost, which a network-bound
        // socket can't reach; 3.9.0 only exempted the torrent (v3.9.0 AndroidDownloadScheduler.kt:207).
        val client = if (network != null && transfer.item.torrent == null && !isLoopbackDownloadUrl(transfer.item.sourceUrl)) {
            downloadHttpClient.newBuilder()
                .socketFactory(network.socketFactory)
                .dns { network.getAllByName(it).toList() }
                .connectionPool(ConnectionPool())
                .build()
        } else downloadHttpClient
        val powerId = transfer.item.fileName
        val subtitles = CoroutineScope(currentCoroutineContext()).launch {
            try {
                DownloadSubtitles.prepare(transfer.item, destination.toURI().toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Subtitle preparation failed for $fileName", error)
            }
        }
        try {
            var lastProgressAt = 0L
            // Where this attempt began; re-reading bytes that are already on disk is not progress.
            var attemptStartBytes: Long? = null
            val onHeaders: (Long?, String?) -> Unit = { total, validator ->
                updateActive(transfer) { it.copy(validator = validator, item = it.item.copy(totalBytes = total)) }
            }
            val reportProgress: (Long, Long?) -> Unit = { bytes, total ->
                val now = SystemClock.elapsedRealtime()
                if (attemptStartBytes == null) attemptStartBytes = bytes
                if (now - lastProgressAt >= 1_000L || bytes == total) {
                    lastProgressAt = now
                    DownloadPowerLocks.hold(context, powerId)
                    updateActive(transfer) {
                        it.copy(
                            retryCount = if (madeNewProgress(bytes, it.item.downloadedBytes, attemptStartBytes ?: bytes)) 0 else it.retryCount,
                            item = it.item.copy(downloadedBytes = bytes, totalBytes = total),
                        )
                    }?.let(onProgress)
                }
            }

            val exportFolder = transfer.exportTreeUri?.let { treeUri ->
                AndroidDownloadExport.writableFolder(treeUri)
            }
            if (transfer.exportTreeUri != null && exportFolder == null) {
                // Moving on to app storage would restart from 0 and strand the partial file in the lost folder. Paused,
                // not failed: the repository shows the reason and starts it again when the folder can be written.
                Log.w(TAG, "Download location unavailable, pausing $fileName")
                DownloadFolderWait.set(transfer.item.id, true)
                updateActive(transfer) { it.copy(item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null)) }
                notifyCurrent(fileName)
                return@withLock false
            }
            transfer.item.resumeFromFileName?.let { adoptPartialFile(it, fileName) }
            val partialDocument = if (exportFolder != null && !destination.isFile) {
                directPartial(transfer, exportFolder)
            } else null
            if (!isActive(transfer)) return@withLock false

            if (partialDocument != null) {
                transferSource(
                    transfer = transfer,
                    sink = AndroidDownloadExport.sink(partialDocument),
                    client = client,
                    onHeaders = { total, validator ->
                        requireRoomInFolder(transfer, total)
                        onHeaders(total, validator)
                    },
                    onProgress = reportProgress,
                    onDrop = { DownloadPowerLocks.release(powerId) },
                )
                currentCoroutineContext().ensureActive()
                subtitles.join()
                if (!isActive(transfer)) return@withLock false
                // Provider round trips stay outside the store lock; only the state change is committed inside it.
                val finalName = store.get(fileName)?.archive?.let { nameForInnerVideo(fileName, it.entryName) } ?: fileName
                val finalUri = AndroidDownloadExport.finalizePartial(partialDocument, finalName).toString()
                runCatching { AndroidDownloadExport.moveSubtitles(destination, finalUri) }
                val bytes = runCatching { AndroidDownloadExport.sink(finalUri).length() }.getOrNull()
                val finalized = updateActive(transfer) { current ->
                    val size = bytes ?: current.item.downloadedBytes
                    current.copy(
                        partialDocumentUri = null,
                        item = current.item.copy(
                            status = DownloadStatus.Completed,
                            localFileUri = finalUri,
                            downloadedBytes = size,
                            totalBytes = size,
                            errorMessage = null,
                        ),
                    )
                }
                if (finalized?.item?.localFileUri != finalUri) {
                    if (finalized != null) {
                        // Paused in the gap: keep the finished document and let the resume pick it up.
                        updateActive(transfer, allowPaused = true) { it.copy(partialDocumentUri = finalUri) }
                    } else {
                        AndroidDownloadExport.delete(finalUri)
                    }
                }
                return@withLock false
            }

            val partialFile = File(directory, "$fileName.part")
            // A zip unpacked while downloading is saved under the video's own name (".zip" becomes ".mkv").
            fun targetFile() = File(
                directory,
                store.get(fileName)?.archive?.let { nameForInnerVideo(fileName, it.entryName) } ?: fileName,
            )
            if (!destination.isFile && !targetFile().isFile) {
                transferSource(
                    transfer = transfer,
                    sink = FileDownloadSink(partialFile),
                    client = client,
                    onHeaders = { total, validator ->
                        requireRoomOnDisk(transfer, total)
                        onHeaders(total, validator)
                    },
                    onProgress = reportProgress,
                    onDrop = { DownloadPowerLocks.release(powerId) },
                )
            }
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            subtitles.join()
            val target = targetFile()
            if (!target.isFile && !partialFile.renameTo(target)) {
                throw IOException("Could not finalize the downloaded file")
            }
            if (target != destination && exportFolder == null) {
                runCatching { File(destination.path + ".subtitles").renameTo(File(target.path + ".subtitles")) }
            }
            val bytes = target.length()
            val exportedUri = exportFolder?.let { AndroidDownloadExport.copyInto(it, target).toString() }
            if (exportedUri != null && isActive(transfer)) {
                runCatching { AndroidDownloadExport.moveSubtitles(destination, exportedUri) }
            }
            val completed = updateActive(transfer) { current ->
                current.copy(item = current.item.copy(
                    status = DownloadStatus.Completed,
                    localFileUri = exportedUri ?: target.toURI().toString(),
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    errorMessage = null,
                ))
            }
            if (exportedUri != null) {
                if (completed?.item?.localFileUri == exportedUri) target.delete()
                else AndroidDownloadExport.delete(exportedUri)
            }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            val retry = shouldRetryAndroidDownload(error, transfer.retryCount)
            if (retry) updateActive(transfer) { it.copy(retryCount = it.retryCount + 1) }
            else {
                if (error is DownloadNotMediaException || error is ArchiveCrcException) discardPartial(transfer)
                fail(transfer, error)
            }
            retry
        } finally {
            DownloadPowerLocks.release(powerId)
            DownloadNetworkWait.set(transfer.item.id, false)
            subtitles.cancel()
            if (client !== downloadHttpClient) withContext(NonCancellable + Dispatchers.IO) { client.connectionPool.evictAll() }
        }
    }

    /**
     * True when the whole zip and its unpacked video fit in the free space: the zip then downloads like any file
     * (several connections) and is unpacked afterwards; only a phone that cannot hold both unpacks while downloading.
     */
    private fun zipFitsOnDisk(transfer: AndroidDownloadTransfer, plan: ArchiveVideoPlan): Boolean {
        val free = transfer.exportTreeUri?.let { DownloadsStoragePlatform.freeBytesAt(it) }
            ?: runCatching { StatFs(directory.path).availableBytes }.getOrNull()
        return !ForkDownloadHooks.zipNeedsStreaming(free, plan.archiveLength, plan.videoSize)
    }

    /** Fails the download up front, with a plain message, when the rest of the file cannot fit on the phone. */
    private fun requireRoomOnDisk(transfer: AndroidDownloadTransfer, totalBytes: Long?) {
        if (totalBytes == null) return
        val free = runCatching { StatFs(directory.path).availableBytes }.getOrNull() ?: return
        val need = downloadDiskNeedBytes(
            remainingBytes = totalBytes - transfer.item.downloadedBytes,
            torrent = transfer.item.torrent != null,
        )
        if (!hasRoomFor(free, need)) throw DownloadStorageFullException(needBytes = need, freeBytes = free)
    }

    /** The same up-front check for a download written straight into the chosen folder's volume. */
    private fun requireRoomInFolder(transfer: AndroidDownloadTransfer, totalBytes: Long?) {
        if (totalBytes == null) return
        val location = transfer.exportTreeUri ?: return
        val free = DownloadsStoragePlatform.freeBytesAt(location) ?: return
        // A torrent's engine cache stays in app storage; only the file itself lands in the folder.
        val need = downloadDiskNeedBytes(remainingBytes = totalBytes - transfer.item.downloadedBytes, torrent = false)
        if (!hasRoomFor(free, need)) throw DownloadStorageFullException(needBytes = need, freeBytes = free)
    }

    /** Moves another download's partial file to this one's name, once its transfer has let go of it. */
    private suspend fun adoptPartialFile(fromFileName: String, toFileName: String) {
        if (fromFileName == toFileName) return
        lock(fromFileName).withLock {
            val from = File(directory, "$fromFileName.part")
            val to = File(directory, "$toFileName.part")
            if (from.isFile && !to.exists()) from.renameTo(to)
        }
    }

    /** Runs the HTTP transfer; a torrent's file is first started in the P2P engine and read from it. */
    private suspend fun transferSource(
        transfer: AndroidDownloadTransfer,
        sink: DownloadSink,
        client: OkHttpClient,
        onHeaders: (Long?, String?) -> Unit,
        onProgress: (Long, Long?) -> Unit,
        onDrop: () -> Unit,
    ) {
        // A dropped connection never fails the download: wait (1 s, 2 s, 4 s, 8 s, then 10 s) and ask again
        // from the bytes on disk. Each pass re-reads the file length and the saved segment state.
        var drops = 0
        var bytesAtDrop = -1L
        var lastBytes = 0L
        val dropBudget = DropRetryBudget()
        val waitId = transfer.item.id
        val connectionsSetting = DownloadsSettingsRepository.run { ensureLoaded(); connections.value } // fork:hosts:connections
        val progress: (Long, Long?) -> Unit = { bytes, total ->
            lastBytes = bytes
            if (bytes > bytesAtDrop && drops > 0) {
                drops = 0
                dropBudget.reset()
                DownloadNetworkWait.set(waitId, false)
            }
            onProgress(bytes, total)
        }
        // The item the next pass reads from: a cloud (rclone) file's local address is renewed after a drop.
        var source = transfer.item
        val run: suspend (DownloadItem) -> Unit = { item ->
            val plainTransfer: suspend (Boolean) -> Unit = { detectArchive ->
                transferAndroidDownload(
                    item = item,
                    sink = sink,
                    validator = transfer.validator,
                    client = client,
                    safeOffset = store.get(transfer.item.fileName)?.safeOffset,
                    // Written through while paused: a pause cancels the run, whose last report is the one that counts.
                    onSafeOffset = { offset -> updateActive(transfer, allowPaused = true) { it.copy(safeOffset = offset) } },
                    segmentState = store.get(transfer.item.fileName)?.segmentState,
                    segmentCount = connectionsSetting.maxConnections, // fork:hosts:connections
                    autoRamp = connectionsSetting.count == null,
                    onSegmentState = { state -> updateActive(transfer, allowPaused = true) { it.copy(segmentState = state) } },
                    onResumeVerified = {
                        updateActive(transfer) { it.copy(item = it.item.copy(resumeFromFileName = null)) }
                    },
                    onHeaders = onHeaders,
                    onProgress = progress,
                    detectArchive = detectArchive,
                )
            }
            val rememberPlan: (ArchiveVideoPlan) -> Unit = { found ->
                updateActive(transfer, allowPaused = true) { it.copy(archive = found, safeOffset = null, segmentState = null) }
            }
            var archivePlan: ArchiveVideoPlan? = store.get(transfer.item.fileName)?.archive
                // A plan the picker stored for this download (one entry of an archive) wins over any sniffing.
                ?: ArchivePlanHandoff.get(item.id)?.also(rememberPlan)
            // Only a download that has not written a byte can turn out to be an archive; one in progress never switches.
            val canDetect = archivePlan == null && sink.length() == 0L && item.torrent == null &&
                !isLoopbackDownloadUrl(item.sourceUrl)
            if (archivePlan == null && canDetect && isArchiveUrl(item.sourceUrl.substringBefore('?').substringBefore('#'))) {
                // The link says .zip: look inside before downloading anything.
                archivePlan = withContext(downloadDispatcher) { peekArchiveVideo(item, client) }
                    ?.takeUnless { zipFitsOnDisk(transfer, it) } // fork:dl:zip-gate: room for it all -> a normal fast download
                    ?.also(rememberPlan)
                if (archivePlan == null) plainTransfer(false)
            } else if (archivePlan == null) {
                try {
                    plainTransfer(canDetect)
                } catch (_: DownloadArchiveBodyException) {
                    // The body started like a zip although the link did not say so.
                    archivePlan = withContext(downloadDispatcher) { peekArchiveVideo(item, client) }
                        ?.takeUnless { zipFitsOnDisk(transfer, it) } // fork:dl:zip-gate
                        ?.also(rememberPlan)
                    if (archivePlan == null) plainTransfer(false)
                }
            }
            archivePlan?.let { plan ->
                transferArchiveEntry(
                    item = item,
                    plan = plan,
                    sink = sink,
                    client = client,
                    validator = transfer.validator,
                    safeOffset = store.get(transfer.item.fileName)?.safeOffset,
                    onSafeOffset = { offset -> updateActive(transfer, allowPaused = true) { it.copy(safeOffset = offset) } },
                    onHeaders = onHeaders,
                    onProgress = progress,
                )
            }
            // Last look before the caller completes the file: it must not be a saved web page.
            verifyNotWebPage(sink)
        }
        val attempt: suspend () -> Unit = {
            if (transfer.item.torrent != null) {
                AndroidTorrentDownload.withLocalSource(transfer.item, run)
            } else {
                run(source)
            }
        }
        // The connectivity callback tells offline from a dead host; it runs only while this download does.
        PlaybackNetworkState.acquire(context)
        try {
        while (true) {
            try {
                attempt()
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (!isNetworkDrop(error) || !isActive(transfer)) throw error
                // Online with no byte for 10 minutes (dead host, refused, no seeds): not waited out, so the slot frees.
                if (!dropBudget.keepWaiting(SystemClock.elapsedRealtime(), PlaybackNetworkState.isOnline())) throw error
                onDrop()
                bytesAtDrop = lastBytes
                drops++
                DownloadNetworkWait.set(waitId, true)
                Log.w(TAG, "Connection dropped for ${transfer.item.fileName} at $lastBytes bytes, try $drops", error)
                // Offline: wait for the network callback instead of polling, and leave the rclone engine alone.
                if (!PlaybackNetworkState.isOnline()) PlaybackNetworkState.online.first { it }
                delay(downloadNetworkRetryDelayMillis(drops))
                if (RcloneDownloads.isCloudDownload(source) && PlaybackNetworkState.isOnline()) {
                    // The read-only server may have been stopped or moved while nothing flowed; ask for its address again.
                    RcloneDownloads.keepEngineAlive()
                    val renewed = try {
                        RcloneDownloads.freshSource(source)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (renewed != null) {
                        source = source.copy(sourceUrl = renewed.url, sourceHeaders = renewed.headers)
                        updateActive(transfer) {
                            it.copy(item = it.item.copy(sourceUrl = renewed.url, sourceHeaders = renewed.headers))
                        }
                    }
                }
            }
        }
        } finally {
            PlaybackNetworkState.release()
        }
    }

    private fun directPartial(
        transfer: AndroidDownloadTransfer,
        folder: androidx.documentfile.provider.DocumentFile,
    ): String? {
        val current = store.get(transfer.item.fileName)?.takeIf { it.generation == transfer.generation }
            ?: return null
        if (!current.directWrite) return null
        current.partialDocumentUri?.takeIf(AndroidDownloadExport::exists)?.let { return it }
        if (File(directory, "${transfer.item.fileName}.part").isFile) return null
        val created = AndroidDownloadExport.createPartial(folder, transfer.item.fileName)
        val usable = created?.takeIf(AndroidDownloadExport::probeDirectWrite)
        if (created != null && usable == null) AndroidDownloadExport.delete(created.toString())
        val updated = updateActive(transfer) {
            it.copy(partialDocumentUri = usable?.toString(), directWrite = usable != null)
        }
        if (updated?.partialDocumentUri != usable?.toString()) {
            usable?.let { AndroidDownloadExport.delete(it.toString()) }
            return null
        }
        if (usable == null) Log.i(TAG, "Download location can't be written in place, staging ${transfer.item.fileName}")
        return usable?.toString()
    }

    fun isActive(transfer: AndroidDownloadTransfer): Boolean = store.get(transfer.item.fileName)?.let {
        it.generation == transfer.generation && it.item.status == DownloadStatus.Downloading
    } == true

    /** Deletes the partial file of a download whose body turned out to be a web page. */
    private fun discardPartial(transfer: AndroidDownloadTransfer) {
        File(directory, "${transfer.item.fileName}.part").delete()
        store.get(transfer.item.fileName)?.partialDocumentUri?.let(AndroidDownloadExport::delete)
        updateActive(transfer, allowPaused = true) {
            it.copy(
                partialDocumentUri = null,
                segmentState = null,
                safeOffset = null,
                item = it.item.copy(downloadedBytes = 0L),
            )
        }
    }

    fun fail(transfer: AndroidDownloadTransfer, error: Exception) {
        // fork:resume:failure: the repository tells an expired link and another file from any other failure
        when {
            error is DownloadHttpException -> ForkResumeSignals.markStatus(transfer.item.id, error.statusCode)
            error is DownloadDifferentFileException -> ForkResumeSignals.mark(transfer.item.id, ResumeFailure.OtherFile)
        }
        // A segmented run that fell back to one connection cut the file to its prefix; report that, not the old sum.
        val onDisk = File(directory, "${transfer.item.fileName}.part").takeIf { it.isFile }?.length()
        // Storage-full failures cannot write the record either; the state must still become Failed.
        store.updateBestEffort(transfer.item.fileName, transfer.generation) {
            if (it.item.status != DownloadStatus.Downloading) return@updateBestEffort it
            val shown = if (it.segmentState == null && onDisk != null) minOf(it.item.downloadedBytes, onDisk) else it.item.downloadedBytes
            it.copy(item = it.item.copy(
                status = DownloadStatus.Failed,
                errorMessage = error.message ?: "Download failed",
                downloadedBytes = shown,
                updatedAtEpochMs = System.currentTimeMillis(),
            ))
        }
    }

    fun notifyCurrent(fileName: String) {
        store.get(fileName)?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    private fun updateActive(
        transfer: AndroidDownloadTransfer,
        allowPaused: Boolean = false,
        update: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = store.update(transfer.item.fileName, transfer.generation) {
        if (it.item.status == DownloadStatus.Downloading || (allowPaused && it.item.status == DownloadStatus.Paused)) {
            update(it).let { changed -> changed.copy(item = changed.item.copy(updatedAtEpochMs = System.currentTimeMillis())) }
        } else it
    }

    private fun lock(fileName: String): Mutex = locks.getOrPut(fileName) { Mutex() }
    private fun workName(transfer: AndroidDownloadTransfer) = "nuvio-download-${transfer.jobId}"

    companion object {
        const val FILE_NAME = "download_file_name"
        const val GENERATION = "download_generation"
        const val JOB_NAMESPACE = "nuvio-downloads"
        private const val TAG = "NuvioDownloads"
        internal const val SWEEP_GRACE_MS = 10 * 60 * 1000L
    }
}

internal fun shouldRetryAndroidDownload(error: Exception, retries: Int): Boolean =
    retries < 4 && when (error) {
        is DownloadNotMediaException -> false
        is DownloadDifferentFileException -> false // fork:resume
        is DownloadStorageFullException -> false
        is DownloadHttpException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
        // A full disk stays full; retrying only reopens a huge partial file four more times.
        is IOException -> !error.message.orEmpty().contains("ENOSPC")
        else -> false
    }

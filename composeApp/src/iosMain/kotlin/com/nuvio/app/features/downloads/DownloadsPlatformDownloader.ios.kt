package com.nuvio.app.features.downloads

import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSLock
import platform.UIKit.UIBackgroundTaskInvalid
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.SynchronizedObject
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.archive.ArchivePartNames
import com.nuvio.app.features.archive.ArchiveStreamDownloads
import com.nuvio.app.features.p2p.IosTorrentDownloadEngine
import com.nuvio.app.features.p2p.downloadDiskNeedBytes
import com.nuvio.app.features.p2p.downloadStorageFullMessage
import com.nuvio.app.features.p2p.hasRoomFor
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.download_not_media
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.downloads_error_open_partial_file_failed
import nuvio.composeapp.generated.resources.downloads_error_partial_file_not_open
import nuvio.composeapp.generated.resources.downloads_error_write_partial_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSData
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateRunning
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.valueForHTTPHeaderField
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.popoverPresentationController
import kotlinx.cinterop.useContents
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.SEEK_SET
import platform.posix.fread
import platform.posix.fseek
import platform.posix.memcpy
import platform.posix.fwrite
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

private const val BACKGROUND_SESSION_IDENTIFIER = "com.nuvio.app.downloads"
private const val DOWNLOAD_RESOURCE_TIMEOUT_SECONDS = 24.0 * 60.0 * 60.0
private const val LEGACY_DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 60.0

/** A torrent has to find peers behind the loopback server before the first byte, so its requests wait longer. */
private const val TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 300.0
private const val PROGRESS_MIN_INTERVAL_SECONDS = 0.5
private const val PROGRESS_MIN_BYTE_DELTA = 512L * 1024L

private val backgroundSessionCompletionHandlers = mutableMapOf<String, () -> Unit>()

/**
 * Addon subtitles are fetched alongside the video. The download itself runs on a background
 * NSURLSession with no coroutine of its own, so the subtitle fetch gets a scope here and is
 * tracked per download so cancelling the download cancels it too.
 */
private val subtitlePreparationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val subtitlePreparationJobs = LockedMap<String, Job>()

@OptIn(ExperimentalForeignApi::class)
private fun prepareDownloadSubtitles(downloadId: String, request: DownloadPlatformRequest) {
    subtitlePreparationJobs.remove(downloadId)?.cancel()
    val destinationUri = resolveDownloadsBaseDirectory().withAccess { downloadsDirectory ->
        NSURL.fileURLWithPath("$downloadsDirectory/${request.destinationFileName}").absoluteString
    } ?: return
    val job = subtitlePreparationScope.launch {
        try {
            DownloadSubtitles.prepare(request.item, destinationUri)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            // Bundled subtitles are best effort; never fail the video download over them.
        }
    }
    subtitlePreparationJobs[downloadId] = job
    job.invokeOnCompletion { subtitlePreparationJobs.remove(downloadId) }
}

private fun cancelDownloadSubtitles(downloadId: String) {
    subtitlePreparationJobs.remove(downloadId)?.cancel()
}

fun handleDownloadsBackgroundEvents(
    identifier: String,
    completionHandler: () -> Unit,
) {
    backgroundSessionCompletionHandlers[identifier] = completionHandler
    IosBackgroundDownloadCoordinator.ensureSessionCreated()
}

private val hybridHandlesLock = SynchronizedObject()
private val hybridHandles = mutableMapOf<String, HybridDownloadsTaskHandle>()
private var downloadsBackgroundTaskId: ULong = UIBackgroundTaskInvalid

private fun registerHybridHandle(handle: HybridDownloadsTaskHandle) {
    synchronized(hybridHandlesLock) { hybridHandles[handle.downloadId] = handle }
}

private fun unregisterHybridHandle(handle: HybridDownloadsTaskHandle) {
    synchronized(hybridHandlesLock) {
        if (hybridHandles[handle.downloadId] === handle) hybridHandles.remove(handle.downloadId)
    }
}

/**
 * Torrent downloads read from the engine in this process (a loopback URL), so they never go to the
 * background URLSession: its daemon cannot reach our loopback and would fail every one. They stop
 * when the app goes to the background and continue from the .part file (Range) when it returns.
 */
private val torrentHandlesLock = SynchronizedObject()
private val torrentHandles = mutableMapOf<String, TorrentDownloadsTaskHandle>()

@Volatile
private var appInBackground = false

private val torrentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private fun registerTorrentHandle(handle: TorrentDownloadsTaskHandle) {
    synchronized(torrentHandlesLock) { torrentHandles[handle.downloadId] = handle }
}

private fun unregisterTorrentHandle(handle: TorrentDownloadsTaskHandle) {
    synchronized(torrentHandlesLock) {
        if (torrentHandles[handle.downloadId] === handle) torrentHandles.remove(handle.downloadId)
    }
}

private fun torrentHandlesSnapshot(): List<TorrentDownloadsTaskHandle> =
    synchronized(torrentHandlesLock) { torrentHandles.values.toList() }

private fun suspendTorrentDownloadsForBackground() {
    val handles = torrentHandlesSnapshot()
    if (handles.isEmpty()) return
    InAppLogger.info("Downloads/iOS", "App entered background, pausing ${handles.size} torrent download(s) until it returns")
    handles.forEach { it.suspendForBackground() }
}

private fun resumeTorrentDownloadsAfterBackground() {
    val handles = torrentHandlesSnapshot()
    if (handles.isEmpty()) return
    InAppLogger.info("Downloads/iOS", "App is active again, resuming ${handles.size} torrent download(s)")
    handles.forEach { it.resumeAfterBackground() }
}

private fun torrentStreamRequest(item: DownloadItem): P2pStreamRequest {
    val torrent = checkNotNull(item.torrent) { "Not a torrent download" }
    P2pSettingsRepository.ensureLoaded()
    check(P2pSettingsRepository.uiState.value.p2pEnabled) { "P2P streaming is turned off in Settings" }
    return P2pStreamRequest(
        infoHash = torrent.infoHash,
        fileIdx = torrent.fileIdx,
        filename = torrent.filename,
        trackers = torrent.trackers,
        season = item.seasonNumber,
        episode = item.episodeNumber,
    )
}

private fun handlesRunningInApp(): List<HybridDownloadsTaskHandle> =
    synchronized(hybridHandlesLock) { hybridHandles.values.filter { it.isRunningInApp } }

fun pauseDownloadsForAppBackground() {
    appInBackground = true
    suspendTorrentDownloadsForBackground()
    if (handlesRunningInApp().isEmpty()) return
    if (backgroundDownloadsEnabled()) {
        handOffInAppDownloadsNow()
        // A no-Range transfer cannot move to the background session; it gets the grace period and is
        // then paused with its partial file, instead of dying with the suspended process.
        if (handlesRunningInApp().isEmpty()) return
    }
    if (downloadsBackgroundTaskId != UIBackgroundTaskInvalid) return
    val application = UIApplication.sharedApplication
    val taskId = application.beginBackgroundTaskWithName("NuvioDownloadsHandoff") {
        moveInAppDownloadsOffForSuspension()
        endDownloadsBackgroundTask()
    }
    if (taskId == UIBackgroundTaskInvalid) {
        moveInAppDownloadsOffForSuspension()
        return
    }
    downloadsBackgroundTaskId = taskId
}

private fun handOffInAppDownloadsNow() {
    val application = UIApplication.sharedApplication
    var taskId = UIBackgroundTaskInvalid
    taskId = application.beginBackgroundTaskWithName("NuvioDownloadsHandoffNow") {
        if (taskId != UIBackgroundTaskInvalid) application.endBackgroundTask(taskId)
        taskId = UIBackgroundTaskInvalid
    }
    val handles = handlesRunningInApp().filter { it.canHandOffToBackgroundSession }
    InAppLogger.info("Downloads/iOS", "App entered background, handing off ${handles.size} in-app download(s)")
    handles.forEach { it.handOffToBackgroundSession() }
    if (taskId != UIBackgroundTaskInvalid) application.endBackgroundTask(taskId)
    taskId = UIBackgroundTaskInvalid
}

private var appLifecycleObserversInstalled = false

private fun ensureAppLifecycleObservers() {
    if (appLifecycleObserversInstalled) return
    appLifecycleObserversInstalled = true
    val center = NSNotificationCenter.defaultCenter
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        pauseDownloadsForAppBackground()
    }
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        resumeDownloadsForAppForeground()
    }
}

fun resumeDownloadsForAppForeground() {
    appInBackground = false
    endDownloadsBackgroundTask()
    resumeTorrentDownloadsAfterBackground()
}

private fun endDownloadsBackgroundTask() {
    val taskId = downloadsBackgroundTaskId
    if (taskId == UIBackgroundTaskInvalid) return
    downloadsBackgroundTaskId = UIBackgroundTaskInvalid
    UIApplication.sharedApplication.endBackgroundTask(taskId)
}

private fun moveInAppDownloadsOffForSuspension() {
    val handles = handlesRunningInApp()
    if (handles.isEmpty()) return
    if (backgroundDownloadsEnabled()) {
        handles.filter { it.canHandOffToBackgroundSession }.forEach { it.handOffToBackgroundSession() }
        val stayedInApp = handlesRunningInApp().map { it.downloadId }
        if (stayedInApp.isNotEmpty()) DownloadsRepository.pauseDownloads(stayedInApp)
    } else {
        DownloadsRepository.pauseActiveDownloads()
    }
}

private fun backgroundDownloadsEnabled(): Boolean {
    DownloadsSettingsRepository.ensureLoaded()
    return DownloadsSettingsRepository.backgroundDownloads.value
}

private fun hasResumeData(fileName: String): Boolean =
    NSFileManager.defaultManager.fileExistsAtPath(resumeDataPath(fileName, cellular = true)) ||
        NSFileManager.defaultManager.fileExistsAtPath(resumeDataPath(fileName, cellular = false))

@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsPlatformDownloader {
    // A running task's bytes live only in its resume data, which carries the task's cellular rule.
    // So a transfer started under Wi-Fi-only stays Wi-Fi-only until it finishes, even after mobile
    // data is allowed; restarting it under the new rule would discard its progress.
    actual val restartKeepsProgress: Boolean
        get() = true

    // True only where the native engine is linked (the full flavor); the App Store build has none.
    actual val supportsTorrentSource: Boolean
        get() = IosTorrentDownloadEngine.isAvailable

    actual val maxParallelTorrentDownloads: Int
        get() = IosTorrentDownloadEngine.maxParallel

    actual suspend fun prepareTorrent(item: DownloadItem) =
        IosTorrentDownloadEngine.prepare(item.id, torrentStreamRequest(item))

    actual fun discardTorrent(item: DownloadItem) {
        torrentScope.launch { IosTorrentDownloadEngine.discard(item.id) }
    }

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
        onQueued: () -> Unit,
    ): DownloadsTaskHandle {
        ensureAppLifecycleObservers()
        storageShortfallMessage(request.item.torrent != null, request.item.totalBytes, request.item.downloadedBytes)?.let { message ->
            onFailure(message)
            return object : DownloadsTaskHandle {
                override fun cancel() = Unit
            }
        }
        prepareDownloadSubtitles(request.item.id, request)
        request.item.resumeFromFileName?.let {
            // fork:resume:attach: a new link for the same file name: resume data belongs to the old link, the .part stays
            if (it == request.destinationFileName) IosBackgroundDownloadCoordinator.discardResumeData(it)
            adoptPartialFile(it, request.destinationFileName)
            // Report the real adopted length at once; a replaced background download can have shown more.
            val adoptedBytes = resolveDownloadsBaseDirectory().withAccess { directory ->
                fileSizeOrNull("$directory/${request.destinationFileName}.part")
            }?.coerceAtLeast(0L) ?: 0L
            onProgress(adoptedBytes, request.item.totalBytes?.takeIf { total -> total > 0L })
        }
        if (request.item.torrent != null) {
            return startTorrentDownload(request, onProgress, onSuccess, onFailure)
        }
        // Archives are found by their bytes (a small Range probe), or by the plan the picker stored, and are
        // unpacked while they download. A download that already wrote plain bytes keeps its mode.
        if (ArchiveStreamDownloads.worthDetecting(
                request.item.id, request.item.sourceUrl, request.destinationFileName, request.item.downloadedBytes,
            )) {
            return IosArchiveAwareHandle(
                request = request,
                onProgress = onProgress,
                onSuccess = onSuccess,
                onFailure = onFailure,
                onPaused = onPaused,
                startPlain = { startPlainDownload(request, onProgress, onSuccess, onFailure) },
            )
        }
        return startPlainDownload(request, onProgress, onSuccess, onFailure)
    }

    private fun startPlainDownload(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
    ): DownloadsTaskHandle {
        lateinit var handle: HybridDownloadsTaskHandle
        val callbacks = DownloadCallbacks(
            onProgress = onProgress,
            onSuccess = { uri, total ->
                unregisterHybridHandle(handle)
                onSuccess(uri, total)
            },
            onFailure = { message ->
                unregisterHybridHandle(handle)
                onFailure(message)
            },
        )
        handle = HybridDownloadsTaskHandle(request.item.id, request, callbacks)
        registerHybridHandle(handle)
        // A background task may have outlived the last launch; adopt it instead of restarting in-app.
        // The scan can take a moment on a cold start, so it is awaited off the main thread.
        IosBackgroundDownloadCoordinator.runAfterLiveTaskScan {
            if (handle.isCancelled) return@runAfterLiveTaskScan
            val continueInBackgroundSession = IosBackgroundDownloadCoordinator.isTracking(request.item.id) ||
                IosBackgroundDownloadCoordinator.hasLiveTask(request.item.id) ||
                hasResumeData(request.destinationFileName)
            if (continueInBackgroundSession) {
                IosBackgroundDownloadCoordinator.startOrResume(
                    downloadId = request.item.id,
                    request = request,
                    rangeStart = null,
                    callbacks = callbacks,
                )
            } else {
                handle.startInApp()
            }
        }
        return handle
    }

    actual fun restoreItem(item: DownloadItem): DownloadItem =
        if (item.status == DownloadStatus.Downloading) {
            item.copy(status = DownloadStatus.Queued, errorMessage = null)
        } else {
            item
        }

    actual fun pauseRestoredItem(item: DownloadItem) = Unit

    /** Sign-out wipe: stops every running transfer (in-app and background session) and drops resume data. */
    actual fun clearUnfinishedTransfers() {
        // First the session tasks, with a plain cancel that keeps no resume data; the handle cancels then find nothing to save.
        IosBackgroundDownloadCoordinator.cancelAllTransfers()
        val handles = synchronized(hybridHandlesLock) { hybridHandles.values.toList() }
        handles.forEach { it.cancel() }
        IosBackgroundDownloadCoordinator.cancelStaleLiveTasks(emptySet())
        IosBackgroundDownloadCoordinator.discardStaleOrphans(emptySet())
    }

    // A lost folder is reported through the access-lost row (isFolderAccessLost); transfers here do not pause for it.
    actual fun downloadFolderAvailable(): Boolean = true

    actual fun discardStaleTransferFiles(items: List<DownloadItem>) {
        val liveIds = items.filter { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }
            .mapTo(mutableSetOf()) { it.id }
        IosBackgroundDownloadCoordinator.discardStaleOrphans(liveIds)
        IosBackgroundDownloadCoordinator.cancelStaleLiveTasks(liveIds)
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        return resolveDownloadsBaseDirectory().withAccess { downloadsDirectory ->
            val path = localFileUri.toLocalPath() ?: return@withAccess false
            if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
                return@withAccess removePathIfExists(path)
            }

            val fileName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return@withAccess false
            removePathIfExists("$downloadsDirectory/$fileName")
        }
    }

    actual fun removePartialFile(destinationFileName: String): Boolean =
        resolveDownloadsBaseDirectory().withAccess { downloadsDirectory ->
            val destinationPath = "$downloadsDirectory/$destinationFileName"
            NSURL.fileURLWithPath(destinationPath).absoluteString?.let { uri ->
                DownloadSubtitleStorage(uri).remove()
            }
            IosBackgroundDownloadCoordinator.discardResumeData(destinationFileName)
            removePathIfExists("$destinationPath.part")
            // An archive download writes its video under the inner name; that partial goes too.
            ArchivePartNames.extraPartFor(destinationFileName)?.let { extra ->
                removePathIfExists("$downloadsDirectory/$extra")
                ArchivePartNames.forget(destinationFileName)
            }
            removePathIfExists(validatorPath("$destinationPath.part"))
        }

    actual fun partialFileLocation(destinationFileName: String): PartialFileLocation? {
        val base = resolveDownloadsBaseDirectory()
        val name = destinationFileName.trim().takeIf { it.isNotBlank() } ?: return null
        val partPath = "${base.path}/$name.part"
        val finalPath = "${base.path}/$name"
        // A chosen folder is readable only inside a security-scoped access; each read below opens and
        // closes its own (balanced), and a reader's open descriptor stays valid after that.
        // A background-session download has no .part yet; its in-app transfer creates it after Play.
        val size = base.withAccess { fileSizeOrNull(partPath) } ?: 0L
        val finalUri = NSURL.fileURLWithPath(finalPath).absoluteString ?: "file://$finalPath"
        // This downloader writes one stream from byte 0, so the .part length is the contiguous prefix.
        // fork:dl:partial-remote: while the in-app segmented transfer writes holes, the prefix is its first unfinished segment.
        val safeBytes = {
            IosSegmentRegistry.coverage(name)?.runFrom(0L)
                ?: base.withAccess { fileSizeOrNull(partPath) ?: fileSizeOrNull(finalPath) ?: 0L }
        }
        return PartialFileLocation(
            partPath, finalPath, finalUri, size, safeBytes,
            coverage = { IosSegmentRegistry.coverage(name) }, remoteFill = true, // fork:dl:partial-remote
        ) {
            base.withAccess { FileGrowingReader(partPath, finalPath) }
        }
    }

    actual fun prepareForLocalPlayback(downloadId: String) {
        val handle = synchronized(hybridHandlesLock) { hybridHandles[downloadId] } ?: return
        handle.switchToInAppForPlayback()
    }

    actual fun isBackgroundSessionTransfer(downloadId: String): Boolean =
        IosBackgroundDownloadCoordinator.isTracking(downloadId)

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? =
        resolveDownloadsBaseDirectory().withAccess { downloadsDirectory ->
            localFileUri?.toLocalPath()
                ?.takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
                ?.let { path ->
                    return@withAccess NSURL.fileURLWithPath(path).absoluteString ?: "file://$path"
                }

            val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
                ?: localFileUri?.toLocalPath()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: return@withAccess null
            val currentPath = "$downloadsDirectory/$fileName"
            if (NSFileManager.defaultManager.fileExistsAtPath(currentPath)) {
                NSURL.fileURLWithPath(currentPath).absoluteString ?: "file://$currentPath"
            } else {
                null
            }
        }

    /** Shares the files in place (AirDrop and others); folder access stays open until the sheet closes. */
    @OptIn(ExperimentalForeignApi::class)
    actual fun shareFiles(localFileUris: List<String>): Boolean {
        val base = resolveDownloadsBaseDirectory()
        val started = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        fun release() {
            if (started) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
        val urls = localFileUris.mapNotNull { it.toLocalPath() }
            .filter { NSFileManager.defaultManager.fileExistsAtPath(it) }
            .map { NSURL.fileURLWithPath(it) }
        var presenter = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (presenter?.presentedViewController != null) presenter = presenter.presentedViewController
        if (urls.isEmpty() || presenter == null) {
            release()
            return false
        }
        val sheet = UIActivityViewController(activityItems = urls, applicationActivities = null)
        sheet.completionWithItemsHandler = { _, _, _, _ -> release() }
        sheet.popoverPresentationController?.let { popover ->
            popover.sourceView = presenter.view
            popover.sourceRect = presenter.view.bounds.useContents {
                CGRectMake(size.width / 2.0, size.height / 2.0, 1.0, 1.0)
            }
            popover.permittedArrowDirections = 0uL
        }
        presenter.presentViewController(sheet, animated = true, completion = null)
        return true
    }

    actual fun openDownloadsDirectory(): Boolean =
        resolveDownloadsBaseDirectory().withAccess { downloadsDirectory ->
            val fileUrl = NSURL.fileURLWithPath(downloadsDirectory).absoluteString
                ?.takeIf { it.startsWith("file://") }
                ?: return@withAccess false
            val url = NSURL(string = "shareddocuments://" + fileUrl.removePrefix("file://"))
            val application = UIApplication.sharedApplication
            if (!application.canOpenURL(url)) return@withAccess false

            application.openURL(
                url = url,
                options = emptyMap<Any?, Any>(),
                completionHandler = null,
            )
            true
        }
}

/**
 * A plain message when the rest of a download of known size cannot fit on the download volume,
 * null when it fits or the size or free space is unknown. Same rule as Android's up-front check.
 */
private fun storageShortfallMessage(torrent: Boolean, totalBytes: Long?, downloadedBytes: Long): String? {
    val total = totalBytes?.takeIf { it > 0L } ?: return null
    val stats = DownloadsStoragePlatform.getDeviceStorageStats()
    if (stats.totalBytes <= 0L) return null
    val need = downloadDiskNeedBytes(total - downloadedBytes, torrent = torrent)
    return if (hasRoomFor(stats.freeBytes, need)) null else downloadStorageFullMessage(need, stats.freeBytes)
}

private fun startTorrentDownload(
    request: DownloadPlatformRequest,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
    onFailure: (message: String) -> Unit,
): DownloadsTaskHandle {
    lateinit var handle: TorrentDownloadsTaskHandle
    val callbacks = DownloadCallbacks(
        onProgress = onProgress,
        onSuccess = { uri, total ->
            unregisterTorrentHandle(handle)
            onSuccess(uri, total)
        },
        onFailure = { message ->
            unregisterTorrentHandle(handle)
            onFailure(message)
        },
    )
    handle = TorrentDownloadsTaskHandle(request, callbacks)
    registerTorrentHandle(handle)
    // Started while the app is in the background: it would not get to run, so it waits for the foreground.
    if (appInBackground) handle.suspendForBackground() else handle.begin()
    return handle
}

/**
 * Runs a torrent download in the app: the file is started in the download engine and the regular
 * in-app transfer (progress, .part file, Range resume) reads it from the engine's loopback URL.
 * The torrent is released as soon as the transfer ends, paused or not, so it never keeps seeding.
 */
private class TorrentDownloadsTaskHandle(
    private val request: DownloadPlatformRequest,
    private val callbacks: DownloadCallbacks,
) : DownloadsTaskHandle {
    val downloadId: String get() = request.item.id

    private val lock = SynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var run: Job? = null
    private var inner: LegacyDownloadsTaskHandle? = null
    private var cancelled = false
    private var suspended = false

    fun begin() {
        synchronized(lock) {
            if (cancelled || suspended || run != null) return@synchronized
            run = scope.launch { transfer() }
        }
    }

    /** Stops the transfer and the torrent but keeps the .part file; [resumeAfterBackground] continues it. */
    fun suspendForBackground() {
        val (job, local) = synchronized(lock) {
            suspended = true
            val job = run
            val local = inner
            run = null
            inner = null
            job to local
        }
        local?.stopForHandoff()
        job?.cancel()
    }

    fun resumeAfterBackground() {
        synchronized(lock) { suspended = false }
        begin()
    }

    override fun cancel() {
        unregisterTorrentHandle(this)
        cancelDownloadSubtitles(downloadId)
        val (job, local) = synchronized(lock) {
            cancelled = true
            val job = run
            val local = inner
            run = null
            inner = null
            job to local
        }
        local?.cancel()
        job?.cancel()
    }

    private suspend fun transfer() {
        val item = request.item
        try {
            TorrentFetchState.track(item.id) { streamReady ->
                IosTorrentDownloadEngine.withStream(torrentStreamRequest(item), item.id) { localUrl ->
                    streamReady()
                    val finished = CompletableDeferred<Unit>()
                    val local = startLegacyDownload(
                        DownloadPlatformRequest(item.copy(sourceUrl = localUrl)),
                        onProgress = callbacks.onProgress,
                        onSuccess = { uri, total ->
                            callbacks.onSuccess(uri, total)
                            finished.complete(Unit)
                        },
                        onFailure = { message ->
                            callbacks.onFailure(message)
                            finished.complete(Unit)
                        },
                        requestTimeoutSeconds = TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
                    )
                    val stopNow = synchronized(lock) {
                        if (cancelled || suspended) {
                            true
                        } else {
                            inner = local
                            false
                        }
                    }
                    if (stopNow) {
                        local.stopForHandoff()
                        return@withStream
                    }
                    finished.await()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("Downloads/iOS", "torrent download failed: ${error.message}")
            val wanted = synchronized(lock) { !cancelled && !suspended }
            if (wanted) callbacks.onFailure(error.message ?: getString(Res.string.download_failed))
        }
    }
}

private class HybridDownloadsTaskHandle(
    val downloadId: String,
    private val request: DownloadPlatformRequest,
    private val callbacks: DownloadCallbacks,
) : DownloadsTaskHandle {
    private var inApp: LegacyDownloadsTaskHandle? = null

    /** Set by [cancel]; a start that was waiting for the live task scan checks it before it begins. */
    var isCancelled = false
        private set

    val isRunningInApp: Boolean
        get() = inApp != null

    /** A background URLSession task cannot skip the bytes already on disk, so no-Range sources stay in-app. */
    val canHandOffToBackgroundSession: Boolean
        get() = inApp?.canContinueInBackgroundSession != false

    fun startInApp() {
        inApp = startLegacyDownload(request, callbacks.onProgress, callbacks.onSuccess, callbacks.onFailure)
    }

    /**
     * A background-session task keeps its bytes in the system's temporary file until it finishes, so
     * the .part holds only the prefix from before the hand-off. The task is stopped (its resume
     * data dropped) and the in-app transfer continues from the .part length with a Range request.
     */
    fun switchToInAppForPlayback() {
        if (inApp != null || !IosBackgroundDownloadCoordinator.isTracking(downloadId)) return
        InAppLogger.info("Downloads/iOS", "Playing $downloadId: moving it from the background session to the in-app transfer")
        IosBackgroundDownloadCoordinator.stopForInAppTransfer(downloadId) { if (inApp == null) startInApp() }
    }

    fun handOffToBackgroundSession() {
        val current = inApp ?: return
        inApp = null
        current.stopForHandoff()
        InAppLogger.info("Downloads/iOS", "Continuing download $downloadId in the background session")
        IosBackgroundDownloadCoordinator.startOrResume(
            downloadId = downloadId,
            request = request,
            rangeStart = null,
            callbacks = callbacks,
        )
    }

    override fun cancel() {
        isCancelled = true
        unregisterHybridHandle(this)
        cancelDownloadSubtitles(downloadId)
        inApp?.cancel()
        inApp = null
        IosBackgroundDownloadCoordinator.cancelDownload(downloadId)
    }
}

private class LockedMap<K : Any, V : Any> {
    private val lock = SynchronizedObject()
    private val map = mutableMapOf<K, V>()

    operator fun get(key: K): V? = synchronized(lock) { map[key] }
    operator fun set(key: K, value: V) { synchronized(lock) { map[key] = value } }
    fun remove(key: K): V? = synchronized(lock) { map.remove(key) }
    fun getOrPut(key: K, create: () -> V): V = synchronized(lock) { map.getOrPut(key, create) }
    fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }
    val values: List<V> get() = synchronized(lock) { map.values.toList() }
    val keys: List<K> get() = synchronized(lock) { map.keys.toList() }
}

private class DownloadCallbacks(
    val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    val onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
    val onFailure: (message: String) -> Unit,
)

/** Bookkeeping for one in-flight NSURLSessionDownloadTask, alive only as long as this process is. */
private class ActiveDownload(
    val request: DownloadPlatformRequest,
    val taskIdentifier: ULong,
    var callbacks: DownloadCallbacks?,
    /** The cellular rule this transfer runs under; resume data keeps it. */
    val allowsCellular: Boolean,
    val resumedFromData: Boolean = false,
    var retriedWithoutRange: Boolean = false,
    var deliberatelyCancelled: Boolean = false,
    var lastProgressBytes: Long = -1L,
    var lastProgressTimestampSeconds: Double = 0.0,
)

@OptIn(ExperimentalForeignApi::class)
private val IosBackgroundDownloadCoordinator: IosBackgroundDownloadCoordinatorImpl by lazy {
    IosBackgroundDownloadCoordinatorImpl()
}

@OptIn(ExperimentalForeignApi::class)
private class IosBackgroundDownloadCoordinatorImpl : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private var session: NSURLSession? = null
    // The session delegate queue and the caller's thread both touch these, so every access is locked.
    private val activeDownloads = LockedMap<String, ActiveDownload>()
    private val tasksByDownloadId = LockedMap<String, NSURLSessionDownloadTask>()

    /** Consecutive lost-connection restarts per download; cleared once bytes move again. */
    private val networkDrops = LockedMap<String, Int>()
    private val dropBudgets = LockedMap<String, DropRetryBudget>()
    private val retryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val pendingPauses = LockedMap<String, PendingPause>()

    // Background tasks that outlived the previous process, keyed by their taskDescription (the download id).
    private val liveTasks = LockedMap<String, NSURLSessionDownloadTask>()
    private val liveScanLock = SynchronizedObject()
    private var liveScanFinished = false
    private val liveScanSignal = dispatch_semaphore_create(0)
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class PendingPause(val fileName: String) {
        var discard: Boolean = false
        var deferredStart: (() -> Unit)? = null
    }

    fun ensureSessionCreated(): NSURLSession {
        session?.let { return it }
        val configuration = NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(
            BACKGROUND_SESSION_IDENTIFIER,
        ).apply {
            timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
            allowsCellularAccess = true // Each request carries the Wi-Fi-only rule; the session is created once.
            waitsForConnectivity = true
            sessionSendsLaunchEvents = true
        }
        val created = NSURLSession.sessionWithConfiguration(
            configuration = configuration,
            delegate = this,
            delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
        )
        session = created
        scanLiveTasks(created)
        return created
    }

    /** Collects the tasks the system kept running for us; the handler runs on the delegate queue. */
    private fun scanLiveTasks(created: NSURLSession) {
        created.getTasksWithCompletionHandler { _, _, downloadTasks ->
            downloadTasks.orEmpty().filterIsInstance<NSURLSessionDownloadTask>().forEach { task ->
                val id = task.taskDescription
                val state = task.state
                if (id != null && (
                        state == NSURLSessionTaskStateRunning ||
                            state == NSURLSessionTaskStateSuspended
                        )
                ) {
                    liveTasks[id] = task
                }
            }
            synchronized(liveScanLock) { liveScanFinished = true }
            dispatch_semaphore_signal(liveScanSignal)
        }
    }

    /**
     * Waits for the one-time live task scan, in 2 s slices up to 60 s. Both callers run off the main thread; a slow cold
     * start used to time out after 2 s, so a surviving task looked absent (a second writer started, a deleted item's
     * task kept running).
     */
    fun awaitLiveTaskScan() {
        ensureSessionCreated()
        repeat(30) {
            if (synchronized(liveScanLock) { liveScanFinished }) return
            val signalled = dispatch_semaphore_wait(
                liveScanSignal,
                dispatch_time(DISPATCH_TIME_NOW, 2_000_000_000L),
            ) == 0L
            if (signalled) {
                dispatch_semaphore_signal(liveScanSignal) // let any other waiter through too
                return
            }
        }
    }

    /** Runs [block] on the main thread once the live task scan is done, without blocking the caller. */
    fun runAfterLiveTaskScan(block: () -> Unit) {
        ensureSessionCreated()
        if (synchronized(liveScanLock) { liveScanFinished }) {
            block()
            return
        }
        scanScope.launch {
            awaitLiveTaskScan()
            dispatch_async(dispatch_get_main_queue()) { block() }
        }
    }

    fun hasLiveTask(downloadId: String): Boolean = liveTasks.containsKey(downloadId)

    /** Cancels every task this process started, without keeping resume data. */
    fun cancelAllTransfers() {
        (activeDownloads.keys + tasksByDownloadId.keys).toSet().forEach { id ->
            activeDownloads.remove(id)?.deliberatelyCancelled = true
            networkDrops.remove(id)
            dropBudgets.remove(id)
            DownloadNetworkWait.set(id, false)
            tasksByDownloadId.remove(id)?.cancel()
        }
    }

    /** Cancels surviving tasks whose download is no longer queued, so deleted items stop downloading. */
    fun cancelStaleLiveTasks(liveIds: Set<String>) {
        ensureSessionCreated()
        scanScope.launch {
            awaitLiveTaskScan()
            liveTasks.keys.filter { it !in liveIds }.forEach { id ->
                liveTasks.remove(id)?.cancel()
            }
        }
    }

    private fun adoptLiveTask(
        downloadId: String,
        task: NSURLSessionDownloadTask,
        request: DownloadPlatformRequest,
        callbacks: DownloadCallbacks?,
    ) {
        activeDownloads[downloadId] = ActiveDownload(
            request = request,
            taskIdentifier = task.taskIdentifier,
            callbacks = callbacks,
            allowsCellular = task.originalRequest?.allowsCellularAccess ?: mobileDataAllowed(),
        )
        tasksByDownloadId[downloadId] = task
        val offset = effectiveOffset(task)
        reportProgress(
            downloadId = downloadId,
            downloadedBytes = offset + task.countOfBytesReceived,
            totalBytes = task.countOfBytesExpectedToReceive.takeIf { it > 0L }?.let { offset + it },
        )
        if (task.state == NSURLSessionTaskStateSuspended) task.resume()
    }

    fun startOrResume(
        downloadId: String,
        request: DownloadPlatformRequest,
        rangeStart: Long?,
        callbacks: DownloadCallbacks?,
    ) {
        val existing = activeDownloads[downloadId]
        if (existing != null) {
            existing.callbacks = callbacks ?: existing.callbacks
            return
        }

        pendingPauses[downloadId]?.let { pending ->
            pending.deferredStart = { startOrResume(downloadId, request, rangeStart, callbacks) }
            return
        }

        if (rangeStart == null) {
            val live = liveTasks.remove(downloadId)
            if (live != null && (
                    live.state == NSURLSessionTaskStateRunning ||
                        live.state == NSURLSessionTaskStateSuspended
                    )
            ) {
                adoptLiveTask(downloadId, live, request, callbacks)
                return
            }
        }

        if (rangeStart == null && adoptFinishedOrphan(downloadId, request, callbacks)) return
        if (rangeStart == null) adoptKeptTail(request, downloadId)

        if (rangeStart == null) {
            val resumed = takeResumeData(request.destinationFileName)
            if (resumed != null) {
                val (resumeData, allowsCellular) = resumed
                val task = ensureSessionCreated().downloadTaskWithResumeData(resumeData)
                task.taskDescription = downloadId
                activeDownloads[downloadId] = ActiveDownload(
                    request = request,
                    taskIdentifier = task.taskIdentifier,
                    callbacks = callbacks,
                    allowsCellular = allowsCellular,
                    resumedFromData = true,
                )
                tasksByDownloadId[downloadId] = task
                task.resume()
                return
            }
        } else {
            removeResumeData(request.destinationFileName)
        }

        val base = resolveDownloadsBaseDirectory()
        val started = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        try {
            val tempPath = "${base.path}/${request.destinationFileName}.part"
            val resumeFromBytes = rangeStart ?: fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L

            val nativeRequest = buildRequest(
                request,
                rangeStart = resumeFromBytes.takeIf { it > 0L },
                validator = if (resumeFromBytes > 0L) readResumeValidator(tempPath) else null,
            )
            val task = ensureSessionCreated().downloadTaskWithRequest(nativeRequest)
            task.taskDescription = downloadId

            activeDownloads[downloadId] = ActiveDownload(
                request = request,
                taskIdentifier = task.taskIdentifier,
                callbacks = callbacks,
                allowsCellular = nativeRequest.allowsCellularAccess,
            )
            tasksByDownloadId[downloadId] = task
            callbacks?.onProgress?.invoke(resumeFromBytes, request.item.totalBytes?.takeIf { it > 0L })
            task.resume()
        } finally {
            if (started) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
    }

    fun cancelDownload(downloadId: String) {
        val active = activeDownloads.remove(downloadId)
        active?.deliberatelyCancelled = true
        networkDrops.remove(downloadId)
        dropBudgets.remove(downloadId)
        DownloadNetworkWait.set(downloadId, false)
        val task = tasksByDownloadId.remove(downloadId) ?: return
        val fileName = active?.request?.destinationFileName
        if (fileName == null) {
            task.cancel()
            return
        }

        val pending = PendingPause(fileName)
        pendingPauses[downloadId] = pending
        task.cancelByProducingResumeData { resumeData ->
            dispatch_async(dispatch_get_main_queue()) {
                if (pendingPauses[downloadId] === pending) pendingPauses.remove(downloadId)
                if (resumeData != null && !pending.discard) {
                    writeResumeData(fileName, resumeData, active?.allowsCellular ?: mobileDataAllowed())
                }
                pending.deferredStart?.invoke()
            }
        }
    }

    /**
     * Stops the session task of [downloadId] without keeping its resume data, then runs [then]
     * (once the system has finished cancelling it, so the in-app transfer never races its file).
     */
    fun stopForInAppTransfer(downloadId: String, then: () -> Unit) {
        val active = activeDownloads.remove(downloadId)
        active?.deliberatelyCancelled = true
        val task = tasksByDownloadId.remove(downloadId)
        val fileName = active?.request?.destinationFileName
        if (task == null || fileName == null) {
            task?.cancel()
            then()
            return
        }
        val pending = PendingPause(fileName)
        pending.discard = true
        pending.deferredStart = then
        pendingPauses[downloadId] = pending
        task.cancelByProducingResumeData { _ ->
            dispatch_async(dispatch_get_main_queue()) {
                if (pendingPauses[downloadId] === pending) pendingPauses.remove(downloadId)
                removeResumeData(fileName)
                pending.deferredStart?.invoke()
            }
        }
    }

    fun isTracking(downloadId: String): Boolean =
        activeDownloads.containsKey(downloadId) || pendingPauses.containsKey(downloadId)

    fun discardResumeData(fileName: String) {
        pendingPauses.values
            .filter { it.fileName == fileName }
            .forEach { it.discard = true }
        removeResumeData(fileName)
    }

    private fun activeFor(task: NSURLSessionTask): Pair<String, ActiveDownload>? {
        val downloadId = task.taskDescription ?: return null
        val active = activeDownloads[downloadId] ?: return null
        if (active.taskIdentifier != task.taskIdentifier) return null
        return downloadId to active
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didResumeAtOffset: Long,
        expectedTotalBytes: Long,
    ) {
        val (downloadId, _) = activeFor(downloadTask) ?: return
        reportProgress(
            downloadId = downloadId,
            downloadedBytes = resumeOffset(downloadTask) + didResumeAtOffset,
            totalBytes = expectedTotalBytes.takeIf { it > 0L }
                ?.let { resumeOffset(downloadTask) + it },
        )
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        val (downloadId, active) = activeFor(downloadTask) ?: return
        if (didWriteData > 0L) dropBudgets.remove(downloadId)
        if (didWriteData > 0L && networkDrops.remove(downloadId) != null) {
            DownloadNetworkWait.set(active.request.item.id, false)
        }
        // The Range offset only counts when the server answered 206; a 200 body is the whole file.
        val offset = effectiveOffset(downloadTask)
        reportProgress(
            downloadId = downloadId,
            downloadedBytes = offset + totalBytesWritten,
            totalBytes = totalBytesExpectedToWrite.takeIf { it > 0L }
                ?.let { offset + it },
        )
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL,
    ) {
        val downloadId = downloadTask.taskDescription ?: return
        val active = activeFor(downloadTask)?.second
        val request = active?.request
        if (request == null) {
            keepFinishedOrphan(downloadId, downloadTask, didFinishDownloadingToURL.path.orEmpty())
            return
        }

        val statusCode = (downloadTask.response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 200
        val base = resolveDownloadsBaseDirectory()
        val scopedStarted = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        try {
            val tempPath = "${base.path}/${request.destinationFileName}.part"
            val destinationPath = "${base.path}/${request.destinationFileName}"
            val requestedRange = resumeOffset(downloadTask)
            val contentRange = (downloadTask.response as? NSHTTPURLResponse)?.valueForHTTPHeaderField("Content-Range")
            val rangeOutcome = classifyRangeResponse(requestedRange, statusCode, contentRange, knownTotal = null)

            if (rangeOutcome == RangeOutcome.AlreadyComplete && fileSizeOrNull(tempPath) == requestedRange) {
                // The partial file already holds every byte; the 416 only says there is nothing more to send.
                removePathIfExists(didFinishDownloadingToURL.path.orEmpty())
                completeDownload(downloadId, tempPath, destinationPath)
                return
            }

            if (statusCode == 416 && !( active?.retriedWithoutRange ?: false)) {
                removePathIfExists(tempPath)
                activeDownloads.remove(downloadId)
                tasksByDownloadId.remove(downloadId)
                startOrResume(
                    downloadId = downloadId,
                    request = request,
                    rangeStart = 0L,
                    callbacks = active?.callbacks,
                ).also {
                    activeDownloads[downloadId]?.retriedWithoutRange = true
                }
                return
            }

            if (statusCode !in 200..299) {
                ForkResumeSignals.markStatus(downloadId, statusCode) // fork:resume:failure
                finishWithFailure(
                    downloadId,
                    runBlocking { getString(Res.string.network_request_failed_http, statusCode) },
                )
                return
            }

            val isPartialResume = statusCode == 206 && requestedRange > 0L
            // An expired link often answers 200 with a page; never keep that as the video.
            val finishedPath = didFinishDownloadingToURL.path.orEmpty()
            val sniffed = if (isPartialResume) null else readFileHead(finishedPath)
            val responseType = (downloadTask.response as? NSHTTPURLResponse)?.valueForHTTPHeaderField("Content-Type")
            if (looksLikeNonMediaResponse(responseType, sniffed)) {
                removePathIfExists(finishedPath)
                removePathIfExists(tempPath)
                finishWithFailure(downloadId, runBlocking { getString(Res.string.download_not_media) })
                return
            }
            if (isPartialResume && (rangeOutcome != RangeOutcome.Resume || fileSizeOrNull(tempPath) != requestedRange)) {
                // The bytes do not continue the partial file; appending them would corrupt it.
                removePathIfExists(didFinishDownloadingToURL.path.orEmpty())
                removePathIfExists(tempPath)
                finishWithFailure(
                    downloadId,
                    runBlocking { getString(Res.string.downloads_error_finalize_file_failed) },
                )
                return
            }
            if (!isPartialResume) {
                removePathIfExists(tempPath)
            }
            val appended = appendFile(
                fromPath = didFinishDownloadingToURL.path.orEmpty(),
                toPath = tempPath,
                append = isPartialResume,
            )
            if (!appended) {
                finishWithFailure(
                    downloadId,
                    runBlocking { getString(Res.string.downloads_error_finalize_file_failed) },
                )
                return
            }

            if (isPartialResume) {
                // Keep the .part file for Retry when the 206 did not carry the rest of the file.
                val expectedSize = parseContentRangeTotal(
                    (downloadTask.response as? NSHTTPURLResponse)?.valueForHTTPHeaderField("Content-Range"),
                )
                if (expectedSize == null || fileSizeOrNull(tempPath) != expectedSize) {
                    finishWithFailure(
                        downloadId,
                        runBlocking { getString(Res.string.downloads_error_finalize_file_failed) },
                    )
                    return
                }
            }

            completeDownload(downloadId, tempPath, destinationPath)
        } finally {
            if (scopedStarted) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
    }

    private fun orphanPath(downloadId: String): String = "${downloadsDirectoryPath()}/$downloadId.orphan"

    /**
     * A finished transfer whose in-memory record is gone (the app was relaunched for it) is kept under
     * the app's own folder, instead of deleted, until the item starts again and adopts it.
     * Only a complete 200 body is kept; a ranged tail cannot stand alone.
     */
    private fun keepFinishedOrphan(downloadId: String, downloadTask: NSURLSessionDownloadTask, tempPath: String) {
        val statusCode = (downloadTask.response as? NSHTTPURLResponse)?.statusCode?.toInt()
        val offset = resumeOffset(downloadTask)
        if (statusCode == 206 && offset > 0L && tempPath.isNotEmpty()) {
            // A ranged tail finished while no transfer was tracked. Keep it next to its offset so the next
            // start can append it to the .part prefix instead of downloading the whole tail again.
            removeKeptTails(downloadId)
            val tail = "${downloadsDirectoryPath()}/$downloadId$TAIL_MARKER$offset"
            if (!moveOrCopy(tempPath, tail)) removePathIfExists(tempPath)
            return
        }
        val complete = statusCode == 200 && offset == 0L
        val target = orphanPath(downloadId)
        if (!complete || tempPath.isEmpty() || !removePathIfExists(target) || !moveOrCopy(tempPath, target)) {
            removePathIfExists(tempPath)
        }
    }

    /** Removes every kept `<id>.orphan` whose id is not in [liveIds], so cancelled items leave no video behind. */
    fun discardStaleOrphans(liveIds: Set<String>) {
        val directory = downloadsDirectoryPath()
        val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(directory, error = null)
            ?.filterIsInstance<String>() ?: return
        names.filter { it.endsWith(".orphan") && it.removeSuffix(".orphan") !in liveIds }
            .forEach { removePathIfExists("$directory/$it") }
        names.filter { it.contains(TAIL_MARKER) && it.substringBeforeLast(TAIL_MARKER) !in liveIds }
            .forEach { removePathIfExists("$directory/$it") }
    }

    private fun keptTailNames(downloadId: String): List<String> {
        val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(downloadsDirectoryPath(), error = null)
            ?.filterIsInstance<String>() ?: return emptyList()
        return names.filter { it.startsWith("$downloadId$TAIL_MARKER") && it.removePrefix("$downloadId$TAIL_MARKER").toLongOrNull() != null }
    }

    private fun removeKeptTails(downloadId: String) {
        val directory = downloadsDirectoryPath()
        keptTailNames(downloadId).forEach { removePathIfExists("$directory/$it") }
    }

    /**
     * Appends a ranged tail kept by [keepFinishedOrphan] to the .part prefix when the prefix is exactly as
     * long as the offset the tail was requested from. The normal start then asks for the rest, which the
     * server answers with 416 when nothing is left and the finish handler completes the file.
     */
    private fun adoptKeptTail(request: DownloadPlatformRequest, downloadId: String) {
        val names = keptTailNames(downloadId)
        if (names.isEmpty()) return
        val directory = downloadsDirectoryPath()
        val base = resolveDownloadsBaseDirectory()
        val started = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        try {
            val partPath = "${base.path}/${request.destinationFileName}.part"
            names.forEach { name ->
                val tailPath = "$directory/$name"
                val offset = name.removePrefix("$downloadId$TAIL_MARKER").toLong()
                if (fileSizeOrNull(partPath) == offset && !fileLooksLikeWebPage(tailPath)) {
                    appendFile(fromPath = tailPath, toPath = partPath, append = true)
                }
                removePathIfExists(tailPath)
            }
        } finally {
            if (started) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
    }

    /** Finishes [request] from a file [keepFinishedOrphan] saved earlier. Returns false when there is none. */
    private fun adoptFinishedOrphan(
        downloadId: String,
        request: DownloadPlatformRequest,
        callbacks: DownloadCallbacks?,
    ): Boolean {
        val orphan = orphanPath(downloadId)
        if (!NSFileManager.defaultManager.fileExistsAtPath(orphan)) return false
        if (fileLooksLikeWebPage(orphan)) {
            removePathIfExists(orphan)
            return false
        }
        val base = resolveDownloadsBaseDirectory()
        val started = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        try {
            val destinationPath = "${base.path}/${request.destinationFileName}"
            removePathIfExists(destinationPath)
            if (!moveOrCopy(orphan, destinationPath)) {
                removePathIfExists(orphan)
                return false
            }
            removePathIfExists("$destinationPath.part")
            removePathIfExists(validatorPath("$destinationPath.part"))
            removeResumeData(request.destinationFileName)
            val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
            callbacks?.onSuccess?.invoke(localFileUri, fileSizeOrNull(destinationPath))
            return true
        } finally {
            if (started) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
    }

    /** Moves the finished partial file into place and reports success. The caller holds folder access. */
    private fun completeDownload(downloadId: String, tempPath: String, destinationPath: String) {
        if (fileLooksLikeWebPage(tempPath)) {
            removePathIfExists(tempPath)
            finishWithFailure(downloadId, runBlocking { getString(Res.string.download_not_media) })
            return
        }
        removePathIfExists(destinationPath)
        removePathIfExists(validatorPath(tempPath))
        val moved = moveOrCopy(tempPath, destinationPath)
        if (!moved) {
            finishWithFailure(
                downloadId,
                runBlocking { getString(Res.string.downloads_error_finalize_file_failed) },
            )
            return
        }

        val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
        val finalSize = fileSizeOrNull(destinationPath)
        val callbacks = activeDownloads.remove(downloadId)?.callbacks
        tasksByDownloadId.remove(downloadId)
        if (callbacks != null) {
            callbacks.onSuccess(localFileUri, finalSize)
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        val (downloadId, active) = activeFor(task) ?: return
        tasksByDownloadId.remove(downloadId)
        if (didCompleteWithError == null) return
        if (active.deliberatelyCancelled) {
            activeDownloads.remove(downloadId)
            return
        }
        val isCancelled = didCompleteWithError.domain == NSURLErrorDomain &&
            didCompleteWithError.code == NSURLErrorCancelled
        val newResumeData = didCompleteWithError.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData
        if (active.resumedFromData && !isCancelled && newResumeData == null) {
            activeDownloads.remove(downloadId)
            // The resume data was refused (the server's file changed, or it expired). Fall back to the
            // partial file, if any, instead of throwing every byte away. An error that carries fresh
            // resume data is an ordinary interruption and takes the path below.
            startOrResume(downloadId, active.request, rangeStart = null, callbacks = active.callbacks)
            return
        }
        newResumeData?.let { data ->
            writeResumeData(active.request.destinationFileName, data, active.allowsCellular)
        }
        if (!isCancelled && didCompleteWithError.domain == NSURLErrorDomain &&
            isRetryableNetworkErrorCode(didCompleteWithError.code) &&
            // Offline codes wait without a limit; online with no byte for 10 minutes the item fails and frees its slot.
            dropBudgets.getOrPut(downloadId) { DropRetryBudget() }.keepWaiting(
                (NSDate().timeIntervalSince1970 * 1000.0).toLong(),
                online = !isOfflineErrorCode(didCompleteWithError.code),
            )) {
            // A lost connection is waited out, never given up on: the same transfer starts again after a short
            // delay, from the resume data written above or else from the .part length.
            val attempt = (networkDrops[downloadId] ?: 0) + 1
            networkDrops[downloadId] = attempt
            DownloadNetworkWait.set(active.request.item.id, true)
            // Kept in activeDownloads, so a pause during the wait finds the entry gone and the restart stands down.
            activeDownloads[downloadId] = active
            retryScope.launch {
                delay(downloadNetworkRetryDelayMillis(attempt))
                if (activeDownloads[downloadId] !== active || active.deliberatelyCancelled) return@launch
                activeDownloads.remove(downloadId)
                startOrResume(downloadId, active.request, rangeStart = null, callbacks = active.callbacks)
            }
            return
        }
        networkDrops.remove(downloadId)
        dropBudgets.remove(downloadId)
        DownloadNetworkWait.set(active.request.item.id, false)
        finishWithFailure(downloadId, didCompleteWithError.localizedDescription)
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        val identifier = session.configuration.identifier ?: return
        backgroundSessionCompletionHandlers.remove(identifier)?.invoke()
    }

    private fun finishWithFailure(downloadId: String, message: String) {
        val callbacks = activeDownloads.remove(downloadId)?.callbacks
        if (callbacks != null) {
            callbacks.onFailure(message)
        }
    }

    private fun reportProgress(downloadId: String, downloadedBytes: Long, totalBytes: Long?) {
        val active = activeDownloads[downloadId]
        val now = NSDate().timeIntervalSince1970
        val byteDelta = downloadedBytes - (active?.lastProgressBytes ?: -1L)
        val timeDelta = now - (active?.lastProgressTimestampSeconds ?: 0.0)
        val reachedEnd = totalBytes != null && downloadedBytes >= totalBytes
        if (
            active != null &&
            active.lastProgressBytes >= 0L &&
            !reachedEnd &&
            byteDelta < PROGRESS_MIN_BYTE_DELTA &&
            timeDelta < PROGRESS_MIN_INTERVAL_SECONDS
        ) {
            return
        }
        active?.lastProgressBytes = downloadedBytes
        active?.lastProgressTimestampSeconds = now

        val callbacks = active?.callbacks
        if (callbacks != null) {
            callbacks.onProgress(downloadedBytes, totalBytes)
        }
    }

    private fun answeredWithFullBody(downloadTask: NSURLSessionDownloadTask): Boolean {
        val statusCode = (downloadTask.response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: return false
        return statusCode != 206
    }

    private fun effectiveOffset(downloadTask: NSURLSessionDownloadTask): Long =
        if (answeredWithFullBody(downloadTask)) 0L else resumeOffset(downloadTask)

    private fun resumeOffset(downloadTask: NSURLSessionDownloadTask): Long {
        val rangeHeader = downloadTask.originalRequest?.valueForHTTPHeaderField("Range") ?: return 0L
        return rangeHeader.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0L
    }

    private fun buildRequest(request: DownloadPlatformRequest, rangeStart: Long?, validator: String? = null): NSMutableURLRequest {
        val nativeRequest = NSMutableURLRequest(
            uRL = NSURL(string = request.sourceUrl),
            cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
            timeoutInterval = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS,
        )
        nativeRequest.setHTTPMethod("GET")
        downloadRequestHeaders(request.sourceHeaders).forEach { (key, value) -> nativeRequest.setValue(value, forHTTPHeaderField = key) } // fork:hosts:headers
        if (rangeStart != null && rangeStart > 0L) {
            nativeRequest.setValue("bytes=$rangeStart-", forHTTPHeaderField = "Range")
            // A changed file answers 200 with the whole body, which the finish handler already restarts from byte 0.
            validator?.let { nativeRequest.setValue(it, forHTTPHeaderField = "If-Range") }
        }
        nativeRequest.setAllowsCellularAccess(mobileDataAllowed())
        return nativeRequest
    }
}

@OptIn(ExperimentalForeignApi::class)
private const val TAIL_MARKER = ".tail-"

private fun appendFile(fromPath: String, toPath: String, append: Boolean): Boolean {
    if (!append) {
        return moveOrCopy(fromPath, toPath)
    }
    return copyByAppending(fromPath, toPath)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun moveOrCopy(fromPath: String, toPath: String): Boolean {
    val manager = NSFileManager.defaultManager
    val targetExistedBefore = manager.fileExistsAtPath(toPath)
    val moveError = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        if (manager.moveItemAtPath(fromPath, toPath, error.ptr)) return true
        error.value
    }
    InAppLogger.warn(
        "Downloads/iOS",
        "move failed from=$fromPath to=$toPath domain=${moveError?.domain} code=${moveError?.code} ${moveError?.localizedDescription}",
    )
    val copyError = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        if (manager.copyItemAtPath(fromPath, toPath, error.ptr)) {
            manager.removeItemAtPath(fromPath, null)
            return true
        }
        error.value
    }
    InAppLogger.warn(
        "Downloads/iOS",
        "copy failed from=$fromPath to=$toPath domain=${copyError?.domain} code=${copyError?.code} ${copyError?.localizedDescription}",
    )
    // A failed move or copy can leave a partial target behind; appending to it would duplicate the head.
    if (!targetExistedBefore) manager.removeItemAtPath(toPath, null)
    val copied = copyByAppending(fromPath, toPath)
    if (!copied && !targetExistedBefore) manager.removeItemAtPath(toPath, null)
    return copied
}

@OptIn(ExperimentalForeignApi::class)
private fun copyByAppending(fromPath: String, toPath: String): Boolean {
    val input = fopen(fromPath, "rb") ?: return false
    val output = fopen(toPath, "ab")
    if (output == null) {
        fclose(input)
        return false
    }

    val ok = runCatching {
        val buffer = ByteArray(64 * 1024)
        buffer.usePinned { pinned ->
            while (true) {
                val read = fread(pinned.addressOf(0), 1uL, buffer.size.convert(), input).toInt()
                if (read <= 0) break
                val written = fwrite(pinned.addressOf(0), 1uL, read.convert(), output).toLong()
                if (written != read.toLong()) return@runCatching false
            }
            true
        }
    }.getOrDefault(false)

    fclose(input)
    val closed = fclose(output) == 0
    if (ok && closed) {
        NSFileManager.defaultManager.removeItemAtPath(fromPath, null)
    }
    return ok && closed
}

/** Moves another download's partial file to this one's name, and forgets the old one's resume data. */
@OptIn(ExperimentalForeignApi::class)
private fun adoptPartialFile(fromFileName: String, toFileName: String) {
    if (fromFileName == toFileName) return
    IosBackgroundDownloadCoordinator.discardResumeData(fromFileName)
    resolveDownloadsBaseDirectory().withAccess { directory ->
        val from = "$directory/$fromFileName.part"
        val to = "$directory/$toFileName.part"
        val manager = NSFileManager.defaultManager
        if (manager.fileExistsAtPath(from) && !manager.fileExistsAtPath(to)) {
            manager.moveItemAtPath(from, to, null)
        }
    }
}

/** Where the seek cache keeps its files: the app's own downloads folder, so a download can take one over. */
internal fun seekCacheDirectoryPath(): String = downloadsDirectoryPath()

/**
 * Moves a seek cache file to the `.part` of the download [fileName] in the downloads folder. Returns the new
 * path, or null when a `.part` of that name already exists or the move failed.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun moveSeekCacheToPart(cachePath: String, fileName: String): String? =
    resolveDownloadsBaseDirectory().withAccess { directory ->
        val to = "$directory/$fileName.part"
        val manager = NSFileManager.defaultManager
        if (!manager.fileExistsAtPath(to) && manager.moveItemAtPath(cachePath, to, null)) to else null
    }

/** Reads exactly [length] bytes at [offset]; an empty array when the file cannot give them. */
@OptIn(ExperimentalForeignApi::class)
private fun readLocalBytes(path: String, offset: Long, length: Int): ByteArray {
    val file = fopen(path, "rb") ?: return ByteArray(0)
    try {
        if (fseek(file, offset, SEEK_SET) != 0) return ByteArray(0)
        val buffer = ByteArray(length)
        val read = buffer.usePinned { fread(it.addressOf(0), 1.convert(), length.convert(), file).toInt() }
        return if (read == length) buffer else ByteArray(0)
    } finally {
        fclose(file)
    }
}

/** Fetches a small byte range, for comparing a partial file with what a source serves. Null when it fails. */
@OptIn(ExperimentalForeignApi::class)
private suspend fun fetchRangeProbe(request: DownloadPlatformRequest, start: Long, endInclusive: Long): RangeProbe? {
    val nativeRequest = NSMutableURLRequest(
        uRL = NSURL(string = request.sourceUrl),
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = LEGACY_DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
    )
    nativeRequest.setHTTPMethod("GET")
    nativeRequest.setAllowsCellularAccess(mobileDataAllowed())
    downloadRequestHeaders(request.sourceHeaders).forEach { (key, value) -> nativeRequest.setValue(value, forHTTPHeaderField = key) } // fork:hosts:headers
    nativeRequest.setValue("bytes=$start-$endInclusive", forHTTPHeaderField = "Range")
    val answer = CompletableDeferred<RangeProbe?>()
    val task = NSURLSession.sharedSession.dataTaskWithRequest(nativeRequest) { data, response, error ->
        val http = response as? NSHTTPURLResponse
        if (error != null || http == null) {
            answer.complete(null)
        } else {
            val size = data?.length?.toInt() ?: 0
            val bytes = ByteArray(size)
            if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), data!!.bytes, data.length) }
            val etag = http.valueForHTTPHeaderField("ETag")?.takeUnless { it.startsWith("W/") }
            answer.complete(RangeProbe(http.statusCode.toInt(), http.valueForHTTPHeaderField("Content-Range"), bytes, etag ?: http.valueForHTTPHeaderField("Last-Modified")))
        }
    }
    task.resume()
    return try {
        answer.await()
    } finally {
        if (!answer.isCompleted) task.cancel()
    }
}

private data class DownloadsBaseDirectory(val path: String, val scopedUrl: NSURL?)

@OptIn(ExperimentalForeignApi::class)
private fun downloadsDirectoryPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Documents/nuvio_downloads"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    excludeFromBackupOnce(path)
    return path
}

private var downloadsExcludedFromBackup = false

/**
 * Downloads can be many GB and can be downloaded again, so they must not be part of iCloud or
 * computer backups. The flag is set on the folder and covers everything inside it, files that
 * were downloaded before this change included.
 */
@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackupOnce(path: String) {
    if (downloadsExcludedFromBackup) return
    val excluded = NSURL.fileURLWithPath(path)
        .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    if (excluded) downloadsExcludedFromBackup = true
}

@OptIn(ExperimentalForeignApi::class)
private fun resolveDownloadsBaseDirectory(): DownloadsBaseDirectory {
    val bookmarkBase64 = DownloadsSettingsRepository.downloadLocationUri.value
    val resolvedUrl = bookmarkBase64?.let(::resolveDownloadLocationBookmark)
    val resolvedPath = resolvedUrl?.path
    return if (resolvedUrl != null && resolvedPath != null) {
        DownloadsBaseDirectory(resolvedPath, resolvedUrl)
    } else {
        DownloadsBaseDirectory(downloadsDirectoryPath(), null)
    }
}

private fun <T> DownloadsBaseDirectory.withAccess(block: (String) -> T): T {
    val started = scopedUrl?.startAccessingSecurityScopedResource() ?: false
    try {
        return block(path)
    } finally {
        if (started) scopedUrl?.stopAccessingSecurityScopedResource()
    }
}

/** Runs [block] with the folder downloads are saved to (the chosen one, else the app's own) opened for access. */
internal fun <T> withDownloadsDirectory(block: (String) -> T): T = resolveDownloadsBaseDirectory().withAccess(block)

private fun validatorPath(tempPath: String): String = "$tempPath.validator"

/** The ETag/Last-Modified saved beside a .part file, or null when none was captured. */
private fun readResumeValidator(tempPath: String): String? =
    readFileHead(validatorPath(tempPath), maxBytes = 1024).decodeToString().trim().takeIf { it.isNotEmpty() }

/** Saves [validator] beside the .part file it describes; a null value clears any older one. */
@OptIn(ExperimentalForeignApi::class)
private fun writeResumeValidator(tempPath: String, validator: String?) {
    val path = validatorPath(tempPath)
    removePathIfExists(path)
    val bytes = validator?.encodeToByteArray()?.takeIf { it.isNotEmpty() } ?: return
    val file = fopen(path, "wb") ?: return
    try {
        bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun removePathIfExists(path: String): Boolean {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
    return NSFileManager.defaultManager.removeItemAtPath(path, null)
}

/** Up to [maxBytes] bytes from the start of [path]; empty when it can't be read. */
@OptIn(ExperimentalForeignApi::class)
private fun readFileHead(path: String, maxBytes: Int = NON_MEDIA_SNIFF_BYTES): ByteArray {
    val file = fopen(path, "rb") ?: return ByteArray(0)
    try {
        val buffer = ByteArray(maxBytes)
        val read = buffer.usePinned { fread(it.addressOf(0), 1.convert(), maxBytes.convert(), file).toInt() }
        return if (read > 0) buffer.copyOf(read) else ByteArray(0)
    } finally {
        fclose(file)
    }
}

private fun fileLooksLikeWebPage(path: String): Boolean =
    looksLikeNonMediaResponse(null, readFileHead(path))

@OptIn(ExperimentalForeignApi::class)
private fun fileSizeOrNull(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}

private fun String.toLocalPath(): String? {
    val value = trim()
    if (value.startsWith("file:")) {
        return NSURL(string = value).path ?: value.removePrefix("file://")
    }
    return value.takeIf { it.isNotBlank() }
}

@OptIn(ExperimentalForeignApi::class)
private fun resumeDataDirectoryPath(): String {
    val path = "${NSHomeDirectory().trimEnd('/')}/Library/Application Support/nuvio_download_resume"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return path
}

private fun mobileDataAllowed(): Boolean {
    DownloadsSettingsRepository.ensureLoaded()
    return DownloadsSettingsRepository.allowMobileDataDownloads.value
}

// Resume data keeps the request it was created with, including its cellular rule, so it is
// filed by that rule. Wi-Fi-only data is always safe to reuse; cellular data only while allowed.
private fun resumeDataPath(fileName: String, cellular: Boolean): String =
    "${resumeDataDirectoryPath()}/$fileName${if (cellular) "" else ".wifi"}.resumedata"

private fun removeResumeData(fileName: String) {
    removePathIfExists(resumeDataPath(fileName, cellular = true))
    removePathIfExists(resumeDataPath(fileName, cellular = false))
}

@OptIn(ExperimentalForeignApi::class)
private fun writeResumeData(fileName: String, data: NSData, cellular: Boolean) {
    removeResumeData(fileName)
    data.writeToFile(resumeDataPath(fileName, cellular), atomically = true)
}

@OptIn(ExperimentalForeignApi::class)
private fun takeResumeData(fileName: String): Pair<NSData, Boolean>? {
    val candidates = if (mobileDataAllowed()) listOf(true, false) else listOf(false)
    val taken = candidates.firstNotNullOfOrNull { cellular ->
        NSData.dataWithContentsOfFile(resumeDataPath(fileName, cellular))
            ?.takeIf { it.length > 0uL }
            ?.let { it to cellular }
    }
    // Only the data that is used goes: cellular data skipped while mobile data is off is the progress of a large
    // transfer, and is wanted again when mobile data is allowed.
    if (taken != null) removePathIfExists(resumeDataPath(fileName, taken.second))
    return taken
}

@OptIn(ExperimentalForeignApi::class)
private fun startLegacyDownload(
    request: DownloadPlatformRequest,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
    onFailure: (message: String) -> Unit,
    requestTimeoutSeconds: Double = LEGACY_DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
): LegacyDownloadsTaskHandle {
    val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.Default)
    val handle = LegacyDownloadsTaskHandle(request.item.id, job)

    scope.launch {
        val base = resolveDownloadsBaseDirectory()
        val scopedStarted = base.scopedUrl?.startAccessingSecurityScopedResource() ?: false
        val destinationPath = "${base.path}/${request.destinationFileName}"
        val tempPath = "$destinationPath.part"

        try {
            IosBackgroundDownloadCoordinator.discardResumeData(request.destinationFileName)
            ForkIosSegments.discardInterruptedRun(tempPath) // fork:dl:segments
            var resumeFromBytes = fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L
            if (resumeFromBytes > 0L && request.item.resumeFromFileName != null) {
                // The partial file came from another link: continue it only if this one serves the same bytes (fork:resume:verify).
                val verdict = checkSameFile(
                    finished = prefixRanges(resumeFromBytes),
                    expectedTotal = request.item.totalBytes,
                    previousValidator = readResumeValidator(tempPath),
                    readLocal = { offset, length -> readLocalBytes(tempPath, offset, length) },
                    fetchRemote = { start, end -> fetchRangeProbe(request, start, end) },
                )
                when (verdict) {
                    is SameFile.Yes -> Unit
                    is SameFile.No -> {
                        InAppLogger.info("Downloads/iOS", "Other link serves another file, partial kept: ${verdict.reason}")
                        ForkResumeSignals.mark(request.item.id, ResumeFailure.OtherFile)
                        throw DownloadDifferentFileException(verdict.reason)
                    }
                    is SameFile.Unverified -> {
                        verdict.statusCode?.let { ForkResumeSignals.markStatus(request.item.id, it) }
                        error(verdict.statusCode?.let { getString(Res.string.network_request_failed_http, it) } ?: "Could not check the new link")
                    }
                }
            }
            // fork:dl:segments: many connections at once when the server honours Range; null falls through to one connection
            val segmented = ForkIosSegments.tryRun(
                request = request, tempPath = tempPath, resumeFromBytes = resumeFromBytes,
                validator = readResumeValidator(tempPath), cellular = mobileDataAllowed(),
                roomFor = { total, start -> storageShortfallMessage(false, total, start) == null },
                timeoutSeconds = requestTimeoutSeconds, onProgress = onProgress, sizeOf = { fileSizeOrNull(tempPath) },
            )
            resumeFromBytes = if (segmented != null) 0L else fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L // fork:dl:segments
            var attemptedRangeRequest = segmented == null && resumeFromBytes > 0L
            var retries = 0
            var drops = 0
            val dropBudget = DropRetryBudget()
            var result: IosDownloadResult
            while (true) {
                if (segmented != null) {
                    result = segmented // fork:dl:segments
                    break
                }
                try {
                    result = performLegacyDownloadRequest(
                        request = request,
                        rangeStart = if (attemptedRangeRequest) resumeFromBytes else null,
                        resumeFromBytes = resumeFromBytes,
                        tempPath = tempPath,
                        handle = handle,
                        onProgress = { bytes, total ->
                            if (drops > 0 && bytes > resumeFromBytes) {
                                drops = 0
                                dropBudget.reset()
                                DownloadNetworkWait.set(request.item.id, false)
                            }
                            onProgress(bytes, total)
                        },
                        requestTimeoutSeconds = requestTimeoutSeconds,
                    )
                    break
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    // Like Android: a dropped connection that had made progress is picked up again from the
                    // .part length instead of failing the item. No progress, or too many tries, still fails.
                    val grownTo = fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L
                    if ((error as? IosTransferException)?.isNetworkDrop == true &&
                        // Offline waits without a limit; a 10-minute online stall frees the slot (see DropRetryBudget).
                        dropBudget.keepWaiting(
                            (NSDate().timeIntervalSince1970 * 1000.0).toLong(),
                            online = (error as? IosTransferException)?.isOffline != true,
                        )
                    ) {
                        // A lost connection is waited out, never given up on: ask again from the .part length.
                        if (grownTo > resumeFromBytes) drops = 0
                        drops++
                        InAppLogger.warn("Downloads/iOS", "connection dropped (${error.message}), try $drops from $grownTo")
                        DownloadNetworkWait.set(request.item.id, true)
                        delay(downloadNetworkRetryDelayMillis(drops))
                        resumeFromBytes = grownTo
                        attemptedRangeRequest = grownTo > 0L
                        continue
                    }
                    if (!shouldRetryIosDownload(retries, resumeFromBytes, grownTo)) throw error
                    retries++
                    InAppLogger.warn("Downloads/iOS", "in-app transfer interrupted (${error.message}), retry $retries from $grownTo")
                    delay(iosRetryDelayMillis(retries))
                    resumeFromBytes = grownTo
                    attemptedRangeRequest = true
                }
            }

            val alreadyComplete = attemptedRangeRequest && classifyRangeResponse(
                requestedOffset = resumeFromBytes,
                statusCode = result.statusCode,
                contentRange = result.contentRange,
                knownTotal = null,
            ) == RangeOutcome.AlreadyComplete
            if (attemptedRangeRequest && result.statusCode == 416 && !alreadyComplete) {
                removePathIfExists(tempPath)
                resumeFromBytes = 0L
                attemptedRangeRequest = false
                result = performLegacyDownloadRequest(
                    request = request,
                    rangeStart = null,
                    resumeFromBytes = 0L,
                    tempPath = tempPath,
                    handle = handle,
                    onProgress = onProgress,
                    requestTimeoutSeconds = requestTimeoutSeconds,
                )
            }

            // fork:hosts:refusal: a refused request is asked again after a wait (the original link, a fresh redirect)
            var refusals = 0
            while (!alreadyComplete && isHostRefusalStatus(result.statusCode) && refusals < REFUSAL_RETRIES) {
                refusals += 1
                delay(refusalBackoffMillis(refusals))
                result = performLegacyDownloadRequest(
                    request = request,
                    rangeStart = if (attemptedRangeRequest) resumeFromBytes else null,
                    resumeFromBytes = resumeFromBytes,
                    tempPath = tempPath,
                    handle = handle,
                    onProgress = onProgress,
                    requestTimeoutSeconds = requestTimeoutSeconds,
                )
            }
            if (!alreadyComplete && result.statusCode !in 200..299) {
                ForkResumeSignals.markStatus(request.item.id, result.statusCode) // fork:resume:failure
                error(getString(Res.string.network_request_failed_http, result.statusCode))
            }

            val isPartialResume = attemptedRangeRequest && result.statusCode == 206 && resumeFromBytes > 0L
            val totalBytes = if (alreadyComplete) {
                resumeFromBytes
            } else {
                resolveTotalBytes(
                    startingBytes = if (isPartialResume) resumeFromBytes else 0L,
                    isPartialResume = isPartialResume,
                    contentRangeHeader = result.contentRange,
                    contentLength = result.contentLength,
                )
            }

            if (fileLooksLikeWebPage(tempPath)) {
                removePathIfExists(tempPath)
                error(getString(Res.string.download_not_media))
            }
            removePathIfExists(destinationPath)
            removePathIfExists(validatorPath(tempPath))
            if (!moveOrCopy(tempPath, destinationPath)) {
                error(getString(Res.string.downloads_error_finalize_file_failed))
            }

            val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
            onSuccess(localFileUri, totalBytes ?: fileSizeOrNull(destinationPath))
        } catch (_: CancellationException) {
            handle.cancelNativeTask()
        } catch (error: Throwable) {
            InAppLogger.warn("Downloads/iOS", "legacy download failed: ${error.message}")
            onFailure(error.message ?: getString(Res.string.download_failed))
        } finally {
            DownloadNetworkWait.set(request.item.id, false)
            if (scopedStarted) base.scopedUrl?.stopAccessingSecurityScopedResource()
        }
    }

    return handle
}

private class LegacyDownloadsTaskHandle(
    private val downloadId: String,
    private val job: Job,
) : DownloadsTaskHandle {
    private var task: NSURLSessionTask? = null
    private var session: NSURLSession? = null
    private var delegate: IosDownloadDelegate? = null

    fun attach(task: NSURLSessionTask, session: NSURLSession, delegate: IosDownloadDelegate) {
        this.task = task
        this.session = session
        this.delegate = delegate
    }

    /** False once the server showed it cannot serve ranges: only an in-app transfer can catch up after a drop. */
    val canContinueInBackgroundSession: Boolean
        get() = delegate?.serverIgnoresRanges != true

    fun stopForHandoff() {
        delegate?.stopWriting()
        cancelNativeTask()
        job.cancel()
    }

    override fun cancel() {
        cancelDownloadSubtitles(downloadId)
        // Apple: a cancelled task may still message its delegate; keep it away from the .part file.
        delegate?.stopWriting()
        cancelNativeTask()
        job.cancel()
    }

    fun cancelNativeTask() {
        task?.cancel()
        session?.invalidateAndCancel()
        task = null
        session = null
    }
}

internal data class IosDownloadResult(
    val statusCode: Int,
    val contentRange: String?,
    val contentLength: Long?,
    val contentType: String? = null,
    val acceptRanges: String? = null,
    /** Strong ETag, else Last-Modified: what a later Range request sends as If-Range. */
    val validator: String? = null,
)

/** A finished-with-error transfer; [isNetworkDrop] marks a lost or missing connection that a later try can cure. */
internal class IosTransferException(message: String, val isNetworkDrop: Boolean, val isOffline: Boolean = false) : IllegalStateException(message)

@OptIn(ExperimentalForeignApi::class)
internal class IosDownloadDelegate(
    private val attemptedRangeRequest: Boolean,
    private val resumeFromBytes: Long,
    private val tempPath: String,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    /** Size learned from an earlier response; a catch-up after a dropped no-Range stream needs it. */
    private val knownTotalBytes: Long? = null,
    /** True when the Range request carried If-Range, so a 200 means the file changed, not just "no ranges". */
    private val sentIfRange: Boolean = false,
    /** A message when the rest of a file of this total size cannot fit on disk, null when it fits. */
    private val spaceShortfall: (totalBytes: Long?, startBytes: Long) -> String? = { _, _ -> null },
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val completion = CompletableDeferred<IosDownloadResult>()
    private var result: IosDownloadResult? = null
    private var fileError: Throwable? = null
    private var outputFile: CPointer<FILE>? = null
    private var startingBytesForResponse = 0L
    private var bytesWrittenForResponse = 0L
    private var totalBytesForResponse: Long? = null
    private var lastProgressBytes = -1L
    private var lastProgressTimestampSeconds = 0.0
    private val writeLock = NSLock()
    private var writingStopped = false

    /** Set while a 200 body that replaces a missing range is still being discarded and checked. */
    private var catchUp: CatchUpVerifier? = null

    /** True once a successful response showed the server cannot serve byte ranges; null before one. */
    var serverIgnoresRanges: Boolean? = null
        private set

    suspend fun awaitCompletion(): IosDownloadResult = completion.await()

    fun stopWriting() {
        writeLock.lock()
        writingStopped = true
        writeLock.unlock()
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        writeLock.lock()
        val stopped = writingStopped
        writeLock.unlock()
        if (stopped) {
            // A late response after cancel/hand-off must not reopen (and truncate) the .part file.
            completionHandler(0L)
            return
        }

        val nextResult = didReceiveResponse.toIosDownloadResult()
        result = nextResult

        if (attemptedRangeRequest && nextResult.statusCode == 206 &&
            classifyRangeResponse(resumeFromBytes, 206, nextResult.contentRange, knownTotal = null) is RangeOutcome.Restart
        ) {
            // These bytes do not continue the partial file; drop it so the retry starts clean.
            removePathIfExists(tempPath)
            fileError = IllegalStateException("Server returned an invalid download range")
            completionHandler(0L)
            return
        }

        if (nextResult.statusCode in 200..299 && looksLikePageContentType(nextResult.contentType)) {
            // A page or JSON reply, not the video: drop the partial file and stop before anything is written.
            removePathIfExists(tempPath)
            fileError = IllegalStateException(runBlocking { getString(Res.string.download_not_media) })
            completionHandler(0L)
            return
        }

        if (nextResult.statusCode in 200..299) {
            serverIgnoresRanges = !responseSupportsRanges(nextResult.statusCode, nextResult.acceptRanges, nextResult.contentRange)
            val isPartialResume = attemptedRangeRequest && nextResult.statusCode == 206 && resumeFromBytes > 0L
            // A 200 to a Range request is the whole file again: keep the partial file and discard its first bytes.
            val catchUpPlan = if (attemptedRangeRequest && nextResult.statusCode == 200 && !sentIfRange) {
                planNoRangeCatchUp(resumeFromBytes, nextResult.contentLength, knownTotalBytes, null, null) as? NoRangePlan.CatchUp
            } else null
            catchUp = catchUpPlan?.let {
                val tailLength = catchUpTailLength(it.offset)
                CatchUpVerifier(it.offset, readLocalBytes(tempPath, it.offset - tailLength, tailLength))
            }
            val keepsPartial = isPartialResume || catchUp != null
            // A 200 to a Range request that carried If-Range replaces the file: restart and truncate (below).
            if (!keepsPartial) writeResumeValidator(tempPath, nextResult.validator)
            startingBytesForResponse = if (keepsPartial) resumeFromBytes else 0L
            bytesWrittenForResponse = 0L
            totalBytesForResponse = resolveTotalBytes(
                startingBytes = startingBytesForResponse,
                isPartialResume = isPartialResume,
                contentRangeHeader = nextResult.contentRange,
                contentLength = nextResult.contentLength,
            )

            val shortfall = spaceShortfall(totalBytesForResponse, startingBytesForResponse)
            if (shortfall != null) {
                // Refuse before a byte is written; the partial file stays so a resume keeps its progress.
                fileError = IllegalStateException(shortfall)
                completionHandler(0L)
                return
            }

            writeLock.lock()
            try {
                if (!writingStopped) {
                    outputFile = fopen(tempPath, if (keepsPartial) "ab" else "wb") ?: run {
                        fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
                        null
                    }
                }
            } finally {
                writeLock.unlock()
            }

            reportProgress(startingBytesForResponse, totalBytesForResponse)
        }

        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        writeLock.lock()
        try {
            writeReceivedData(didReceiveData)
        } finally {
            writeLock.unlock()
        }
        // Nothing more can be kept once the file is refused or cannot be written; do not fetch the rest.
        if (fileError != null) dataTask.cancel()
    }

    private fun writeReceivedData(didReceiveData: NSData) {
        val statusCode = result?.statusCode ?: return
        if (statusCode !in 200..299 || fileError != null || writingStopped) return

        val file = outputFile ?: run {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_partial_file_not_open) })
            return
        }

        var skipped = 0
        val verifier = catchUp
        if (verifier != null && !verifier.isDone) {
            val received = ByteArray(didReceiveData.length.toInt())
            if (received.isNotEmpty()) received.usePinned { memcpy(it.addressOf(0), didReceiveData.bytes, didReceiveData.length) }
            while (!verifier.isDone && skipped < received.size) {
                val chunk = received.copyOfRange(skipped, minOf(received.size, skipped + verifier.nextChunk(received.size - skipped)))
                verifier.accept(chunk, chunk.size)
                skipped += chunk.size
            }
            if (!verifier.matches) {
                // The server sent a different file than the partial one; drop it so the retry starts clean.
                removePathIfExists(tempPath)
                fileError = IllegalStateException("Server returned a different file")
                return
            }
            if (skipped == received.size) return
            val fresh = received.size - skipped
            val written = received.usePinned { fwrite(it.addressOf(skipped), 1.convert(), fresh.convert(), file).toLong() }
            return finishWrite(file, written, fresh.toLong())
        }

        val bytesToWrite = didReceiveData.length.toLong()
        val wrote = fwrite(
            didReceiveData.bytes,
            1.convert(),
            bytesToWrite.convert(),
            file,
        ).toLong()
        finishWrite(file, wrote, bytesToWrite)
    }

    private fun finishWrite(file: CPointer<FILE>, wrote: Long, bytesToWrite: Long) {
        if (wrote != bytesToWrite) {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
            return
        }
        fflush(file)

        bytesWrittenForResponse += bytesToWrite
        reportProgress(
            downloadedBytes = startingBytesForResponse + bytesWrittenForResponse,
            totalBytes = totalBytesForResponse,
        )
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        closeOutputFile()

        // A refused response cancels its own task, so the file error is the real reason.
        val error = fileError
        if (error != null) {
            completion.completeExceptionally(error)
            return
        }

        if (didCompleteWithError != null) {
            completion.completeExceptionally(IosTransferException(
                didCompleteWithError.localizedDescription,
                isNetworkDrop = didCompleteWithError.domain == NSURLErrorDomain &&
                    isRetryableNetworkErrorCode(didCompleteWithError.code),
                isOffline = didCompleteWithError.domain == NSURLErrorDomain && isOfflineErrorCode(didCompleteWithError.code),
            ))
            return
        }
        if (catchUp?.isDone == false) {
            completion.completeExceptionally(IllegalStateException("Download ended before all bytes were received"))
            return
        }

        val response = result ?: task.response.toIosDownloadResult()
        if (attemptedRangeRequest && response.statusCode == 206) {
            // A short 206 is valid HTTP; only the Content-Range total says whether the file is whole.
            val expectedSize = parseContentRangeTotal(response.contentRange)
            if (expectedSize == null || fileSizeOrNull(tempPath) != expectedSize) {
                completion.completeExceptionally(
                    IllegalStateException(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) }),
                )
                return
            }
        }

        completion.complete(response)
    }

    private fun closeOutputFile() {
        outputFile?.let { file ->
            fflush(file)
            fclose(file)
        }
        outputFile = null
    }

    private fun reportProgress(downloadedBytes: Long, totalBytes: Long?) {
        val normalizedDownloadedBytes = downloadedBytes.coerceAtLeast(0L)
        val now = NSDate().timeIntervalSince1970
        val byteDelta = normalizedDownloadedBytes - lastProgressBytes
        val timeDelta = now - lastProgressTimestampSeconds
        val reachedEnd = totalBytes != null && normalizedDownloadedBytes >= totalBytes

        if (
            lastProgressBytes >= 0L &&
            !reachedEnd &&
            byteDelta < PROGRESS_MIN_BYTE_DELTA &&
            timeDelta < PROGRESS_MIN_INTERVAL_SECONDS
        ) {
            return
        }

        lastProgressBytes = normalizedDownloadedBytes
        lastProgressTimestampSeconds = now
        onProgress(normalizedDownloadedBytes, totalBytes)
    }
}

private fun NSURLResponse?.toIosDownloadResult(): IosDownloadResult {
    val httpResponse = this as? NSHTTPURLResponse
    return IosDownloadResult(
        statusCode = httpResponse?.statusCode?.toInt() ?: 200,
        contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
        contentType = httpResponse?.valueForHTTPHeaderField("Content-Type"),
        acceptRanges = httpResponse?.valueForHTTPHeaderField("Accept-Ranges"),
        validator = httpResponse?.let { response ->
            response.valueForHTTPHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }
                ?: response.valueForHTTPHeaderField("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
        },
        contentLength = httpResponse
            ?.valueForHTTPHeaderField("Content-Length")
            ?.toLongOrNull()
            ?.takeIf { it > 0L },
    )
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun performLegacyDownloadRequest(
    request: DownloadPlatformRequest,
    rangeStart: Long?,
    resumeFromBytes: Long,
    tempPath: String,
    handle: LegacyDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    requestTimeoutSeconds: Double = LEGACY_DOWNLOAD_REQUEST_TIMEOUT_SECONDS,
): IosDownloadResult {
    val nativeRequest = NSMutableURLRequest(
        uRL = NSURL(string = request.sourceUrl),
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = requestTimeoutSeconds,
    )
    nativeRequest.setHTTPMethod("GET")
    nativeRequest.setAllowsCellularAccess(mobileDataAllowed())
    request.sourceHeaders.forEach { (key, value) ->
        nativeRequest.setValue(value, forHTTPHeaderField = key)
    }
    val validator = if (rangeStart != null && rangeStart > 0L) readResumeValidator(tempPath) else null
    if (rangeStart != null && rangeStart > 0L) {
        nativeRequest.setValue("bytes=$rangeStart-", forHTTPHeaderField = "Range")
        validator?.let { nativeRequest.setValue(it, forHTTPHeaderField = "If-Range") }
    }

    val delegate = IosDownloadDelegate(
        attemptedRangeRequest = rangeStart != null && rangeStart > 0L,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        onProgress = onProgress,
        knownTotalBytes = request.item.totalBytes?.takeIf { it > 0L },
        sentIfRange = validator != null,
        spaceShortfall = { total, startBytes ->
            storageShortfallMessage(request.item.torrent != null, total, startBytes)
        },
    )
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = requestTimeoutSeconds
        timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
        waitsForConnectivity = true
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
    )
    val task = session.dataTaskWithRequest(nativeRequest)

    handle.attach(task, session, delegate)
    onProgress(resumeFromBytes.coerceAtLeast(0L), request.item.totalBytes?.takeIf { it > 0L })
    task.resume()

    return try {
        delegate.awaitCompletion()
    } finally {
        session.finishTasksAndInvalidate()
    }
}

private fun resolveTotalBytes(
    startingBytes: Long,
    isPartialResume: Boolean,
    contentRangeHeader: String?,
    contentLength: Long?,
): Long? {
    parseContentRangeTotal(contentRangeHeader)?.let { return it }
    val normalizedLength = contentLength?.takeIf { it > 0L } ?: return null
    return if (isPartialResume && startingBytes > 0L) startingBytes + normalizedLength else normalizedLength
}

private fun parseContentRangeTotal(headerValue: String?): Long? {
    val value = headerValue?.trim().orEmpty()
    if (value.isBlank()) return null
    val slashIndex = value.lastIndexOf('/')
    if (slashIndex == -1 || slashIndex == value.lastIndex) return null
    val totalPart = value.substring(slashIndex + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}

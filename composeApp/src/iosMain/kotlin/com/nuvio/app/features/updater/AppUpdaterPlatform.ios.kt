@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.updater

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_download_failed
import nuvio.composeapp.generated.resources.updates_install_failed
import org.jetbrains.compose.resources.getString
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSThread
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.NSObject
import kotlin.coroutines.resume

actual object AppUpdaterPlatform {
    actual val isSupported: Boolean = false
    actual val isDebugBuild: Boolean = false
    actual val installsViaSideloader: Boolean = true

    actual fun getSupportedAbis(): List<String> = emptyList()

    actual fun getIgnoredTag(): String? = null

    actual fun setIgnoredTag(tag: String?) = Unit

    actual fun getUpdateChannel(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("nuvio_update_channel")

    actual fun setUpdateChannel(channel: String) {
        NSUserDefaults.standardUserDefaults.setObject(channel, forKey = "nuvio_update_channel")
    }

    actual fun getWhatsNewCache(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("nuvio_whats_new_cache")

    actual fun setWhatsNewCache(payload: String?) {
        val defaults = NSUserDefaults.standardUserDefaults
        if (payload == null) {
            defaults.removeObjectForKey("nuvio_whats_new_cache")
        } else {
            defaults.setObject(payload, forKey = "nuvio_whats_new_cache")
        }
    }

    actual fun deleteDownloadedApk(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, null)
    }

    /** Downloads the IPA to Caches/updates so it can be handed to the share sheet. */
    actual suspend fun downloadApk(
        assetUrl: String,
        assetName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> {
        val url = NSURL.URLWithString(assetUrl)
            ?: return Result.failure(IllegalStateException(getString(Res.string.updates_download_failed)))
        val destination = updatesDirectory() + "/" + assetName.substringAfterLast('/')
        val failureMessage = getString(Res.string.updates_download_failed)
        return suspendCancellableCoroutine { continuation ->
            val delegate = IpaDownloadDelegate(destination, failureMessage, onProgress) { result ->
                if (continuation.isActive) continuation.resume(result)
            }
            val session = NSURLSession.sessionWithConfiguration(
                configuration = NSURLSessionConfiguration.defaultSessionConfiguration,
                delegate = delegate,
                delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
            )
            val task = session.downloadTaskWithURL(url)
            continuation.invokeOnCancellation {
                task.cancel()
                session.invalidateAndCancel()
            }
            task.resume()
        }
    }

    // Nothing to allow on iOS; the controller goes straight to installDownloadedApk, which opens the share sheet.
    actual fun canRequestPackageInstalls(): Boolean = true

    actual fun openUnknownSourcesSettings() = Unit

    actual fun installDownloadedApk(path: String): Result<Unit> {
        // UIKit must be driven from the main thread; the controller may call this from a worker.
        if (!NSThread.isMainThread) {
            var result: Result<Unit> = Result.success(Unit)
            dispatch_sync(dispatch_get_main_queue()) { result = installDownloadedApk(path) }
            return result
        }
        val presenter = topViewController()
        if (presenter == null || !NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return Result.failure(IllegalStateException(runBlocking { getString(Res.string.updates_install_failed) }))
        }
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath(path)),
            applicationActivities = null,
        )
        sheet.popoverPresentationController?.let { popover ->
            popover.sourceView = presenter.view
            popover.sourceRect = presenter.view.bounds.useContents {
                CGRectMake(size.width / 2.0, size.height / 2.0, 1.0, 1.0)
            }
            popover.permittedArrowDirections = 0uL
        }
        presenter.presentViewController(sheet, animated = true, completion = null)
        return Result.success(Unit)
    }

    private fun topViewController(): UIViewController? {
        var controller = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (controller?.presentedViewController != null) {
            controller = controller.presentedViewController
        }
        return controller
    }

    private fun updatesDirectory(): String {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true)
            .firstOrNull() as? String ?: ""
        val dir = "$caches/updates"
        NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        return dir
    }
}

/**
 * Runs on the session's serial delegate queue, so the fields need no lock. [completion] fires once.
 * The temporary file is only valid inside didFinishDownloadingToURL, so it is moved there.
 */
private class IpaDownloadDelegate(
    private val destination: String,
    private val failureMessage: String,
    private val onProgress: (Long, Long?) -> Unit,
    private val completion: (Result<String>) -> Unit,
) : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private var moved = false
    private var failed = false
    private var done = false

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        // The controller callback throws CancellationException once the job is cancelled; that must not cross into ObjC.
        runCatching {
            onProgress(totalBytesWritten, totalBytesExpectedToWrite.takeIf { it > 0L })
        }
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL,
    ) {
        val status = (downloadTask.response as? NSHTTPURLResponse)?.statusCode ?: 200L
        val source = didFinishDownloadingToURL.path
        if (status !in 200L..299L || source == null) {
            failed = true
            return
        }
        val files = NSFileManager.defaultManager
        files.removeItemAtPath(destination, null)
        moved = files.moveItemAtPath(source, toPath = destination, error = null)
        failed = !moved
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        if (done) return
        done = true
        val result = when {
            didCompleteWithError != null -> Result.failure(
                IllegalStateException(didCompleteWithError.localizedDescription),
            )
            moved && !failed -> Result.success(destination)
            else -> Result.failure(IllegalStateException(failureMessage))
        }
        session.finishTasksAndInvalidate()
        completion(result)
    }
}

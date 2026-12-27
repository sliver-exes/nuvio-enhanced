@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsStoragePlatform
import com.nuvio.app.features.downloads.withDownloadsDirectory
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_extract_done
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.valueForHTTPHeaderField
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.FILE
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.fsync
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.memcpy
import platform.posix.truncate

private fun String.toIosPath(): String {
    val value = trim()
    if (value.startsWith("file:")) return NSURL(string = value)?.path ?: value.removePrefix("file://")
    return value
}

internal actual object ArchivePlatform {
    actual fun openLocalSource(uri: String): ArchiveByteSource? = withDownloadsDirectory {
        PosixArchiveSource.open(uri.toIosPath())
    }

    actual fun openRemoteSource(url: String, headers: Map<String, String>): ArchiveByteSource? =
        IosHttpRangeSource.open(url, headers)

    actual fun createOutput(archiveUri: String, fileName: String): ArchiveOutput? {
        val archivePath = archiveUri.toIosPath()
        val directory = archivePath.substringBeforeLast('/', "")
        if (directory.isEmpty()) return null
        return PosixArchiveOutput("$directory/$fileName.part", "$directory/$fileName")
    }

    actual fun createScratchOutput(fileName: String): ArchiveOutput? {
        val directory = NSTemporaryDirectory().trimEnd('/') + "/archive-scratch"
        val manager = NSFileManager.defaultManager
        if (!manager.fileExistsAtPath(directory)) {
            if (!manager.createDirectoryAtPath(directory, true, null, null)) return null
        } else {
            // Left over from a player that was killed: nothing reads those files any more.
            (manager.contentsOfDirectoryAtPath(directory, null) as? List<*>)?.forEach { name ->
                manager.removeItemAtPath("$directory/$name", null)
            }
        }
        // Not under the downloads folder, so no security scope is needed; abort deletes it.
        return PosixArchiveOutput("$directory/$fileName.part", "$directory/$fileName")
    }

    actual fun scratchFreeBytes(): Long? = freeBytesNear("")

    actual fun deleteFile(uri: String): Boolean = withDownloadsDirectory {
        val path = uri.toIosPath()
        !NSFileManager.defaultManager.fileExistsAtPath(path) ||
            NSFileManager.defaultManager.removeItemAtPath(path, null)
    }

    // Used to pick a free name for an unpacked video and to relink one whose record lost its file.
    actual fun findSibling(uri: String, name: String): String? = listSiblings(uri)?.firstOrNull { it.name == name }?.uri

    actual fun listSiblings(uri: String): List<SiblingFile>? = withDownloadsDirectory {
        val directory = uri.toIosPath().substringBeforeLast('/', "")
        if (directory.isEmpty()) return@withDownloadsDirectory null
        val manager = NSFileManager.defaultManager
        (manager.contentsOfDirectoryAtPath(directory, null) as? List<*>)?.mapNotNull { entry ->
            val name = entry as? String ?: return@mapNotNull null
            val path = "$directory/$name"
            val size = (manager.attributesOfItemAtPath(path, null)?.get("NSFileSize") as? Number)?.toLong() ?: 0L
            SiblingFile(NSURL.fileURLWithPath(path).absoluteString ?: "file://$path", name, size)
        }
    }

    actual fun freeBytesNear(uri: String): Long? {
        val stats = DownloadsStoragePlatform.getDeviceStorageStats()
        return if (stats.totalBytes > 0L) stats.freeBytes else null
    }

    actual fun fileName(uri: String): String = uri.toIosPath().substringAfterLast('/')

    actual fun readHead(uri: String, maxBytes: Int): ByteArray {
        val source = openLocalSource(uri) ?: return ByteArray(0)
        return try {
            val buffer = ByteArray(minOf(maxBytes.toLong(), source.length).toInt())
            var read = 0
            while (read < buffer.size) {
                val n = source.readAt(read.toLong(), buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
            buffer.copyOf(read)
        } finally {
            source.close()
        }
    }

    actual fun notifyProgress(
        downloadId: String,
        title: String,
        bytesDone: Long,
        bytesTotal: Long,
        speedBytesPerSecond: Long,
        state: ArchiveNotifyState,
    ) {
        // iOS shows progress in the app; only the end is announced, and only while the app is in the background.
        if (state != ArchiveNotifyState.Done) return
        val body = runBlocking { getString(Res.string.archive_extract_done, title) }
        dispatch_async(dispatch_get_main_queue()) {
            if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) return@dispatch_async
            val content = UNMutableNotificationContent().apply { setTitle(title); setBody(body) }
            UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(
                UNNotificationRequest.requestWithIdentifier("archive_extracted_$downloadId", content, null),
            ) { _ -> }
        }
    }
}

/** Positional reads from a local file through stdio; one instance serves one thread at a time. */
private class PosixArchiveSource private constructor(
    private val file: CPointerFile,
    override val length: Long,
) : ArchiveByteSource {
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= length) return -1
        if (fseek(file, offset, SEEK_SET) != 0) return -1
        val want = minOf(count.toLong(), length - offset).toInt()
        val read = buffer.usePinned { fread(it.addressOf(bufferOffset), 1.convert(), want.convert(), file).toInt() }
        return if (read > 0) read else -1
    }

    override fun close() {
        fclose(file)
    }

    companion object {
        fun open(path: String): PosixArchiveSource? {
            val file = fopen(path, "rb") ?: return null
            if (fseek(file, 0, SEEK_END) != 0) {
                fclose(file)
                return null
            }
            val size = ftell(file)
            return if (size >= 0L) PosixArchiveSource(file, size) else {
                fclose(file)
                null
            }
        }
    }
}

private typealias CPointerFile = kotlinx.cinterop.CPointer<FILE>

/**
 * Writes "name.part" next to the archive and renames it on commit. A folder picked in Files is readable only inside
 * its security scope, so every file operation by path (size, truncate, read, rename, delete) runs in
 * [withDownloadsDirectory]; the open write descriptor stays valid after the scope ends.
 */
private class PosixArchiveOutput(
    private val partPath: String,
    private val finalPath: String,
) : ArchiveOutput {
    private var handle: CPointerFile? = null

    private fun sizeOnDisk(): Long {
        handle?.let { fflush(it) }
        val value = withDownloadsDirectory {
            NSFileManager.defaultManager.attributesOfItemAtPath(partPath, error = null)?.get("NSFileSize")
        }
        return (value as? Number)?.toLong() ?: 0L
    }

    override val length: Long get() = sizeOnDisk()

    private fun output(): CPointerFile = handle ?: withDownloadsDirectory {
        fopen(partPath, "ab") ?: throw IllegalStateException("Could not open the extracted video for writing")
    }.also { handle = it }

    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        val file = output()
        val written = buffer.usePinned { fwrite(it.addressOf(offset), 1.convert(), count.convert(), file).toInt() }
        if (written != count) throw IllegalStateException("Writing the extracted video failed (disk full?)")
    }

    override fun truncate(size: Long) {
        closeHandle()
        withDownloadsDirectory {
            if (NSFileManager.defaultManager.fileExistsAtPath(partPath)) truncate(partPath, size)
        }
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        handle?.let { fflush(it) }
        return withDownloadsDirectory {
            val file = fopen(partPath, "rb")
            if (file == null) {
                -1
            } else {
                try {
                    if (fseek(file, offset, SEEK_SET) != 0) {
                        -1
                    } else {
                        val read = buffer.usePinned { fread(it.addressOf(bufferOffset), 1.convert(), count.convert(), file).toInt() }
                        if (read > 0) read else -1
                    }
                } finally {
                    fclose(file)
                }
            }
        }
    }

    override fun commit(): String {
        handle?.let {
            fflush(it)
            fsync(fileno(it))
        }
        closeHandle()
        val moved = withDownloadsDirectory {
            val manager = NSFileManager.defaultManager
            if (manager.fileExistsAtPath(finalPath)) manager.removeItemAtPath(finalPath, null)
            manager.moveItemAtPath(partPath, finalPath, null)
        }
        check(moved) { "Could not finalize the extracted video" }
        return NSURL.fileURLWithPath(finalPath).absoluteString ?: "file://$finalPath"
    }

    override fun release() = closeHandle()

    override fun abort() {
        closeHandle()
        withDownloadsDirectory { NSFileManager.defaultManager.removeItemAtPath(partPath, null) }
    }

    private fun closeHandle() {
        handle?.let { fclose(it) }
        handle = null
    }
}

/**
 * Range reads over NSURLSession for a remote zip. Each read fetches a window of the file (so a player that
 * reads 64 KB at a time makes few requests) and serves the following reads from it.
 */
private class IosHttpRangeSource private constructor(
    private val url: String,
    private val headers: Map<String, String>,
    override val length: Long,
) : ArchiveByteSource {
    private var window = ByteArray(0)
    private var windowStart = 0L
    private var sequential = 0
    private var lastEnd = -1L

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= length) return -1
        if (offset < windowStart || offset >= windowStart + window.size) {
            sequential = if (offset == lastEnd) sequential + 1 else 0
            val size = if (sequential >= 2) SEQUENTIAL_WINDOW else COLD_WINDOW
            val end = minOf(length - 1, offset + maxOf(count.toLong(), size) - 1)
            val fetched = fetch(url, headers, offset, end) ?: throw IllegalStateException("Range request failed at $offset")
            window = fetched
            windowStart = offset
        }
        val from = (offset - windowStart).toInt()
        val n = minOf(count, window.size - from)
        if (n <= 0) return -1
        window.copyInto(buffer, bufferOffset, from, from + n)
        lastEnd = offset + n
        return n
    }

    override fun close() {
        window = ByteArray(0)
    }

    companion object {
        private const val COLD_WINDOW = 1L shl 20
        private const val SEQUENTIAL_WINDOW = 4L shl 20
        private const val HEAD_BYTES = 8192L
        private const val OPEN_TIMEOUT_SECONDS = 8.0

        fun open(url: String, headers: Map<String, String>): IosHttpRangeSource? {
            // ONE request for the first bytes: the size (Content-Range) and the head that sniffing needs. Short deadline.
            val result = request(url, headers, 0, HEAD_BYTES - 1, OPEN_TIMEOUT_SECONDS) ?: return null
            if (result.status != 206) return null
            val match = RANGE.matchEntire(result.contentRange?.trim().orEmpty())?.groupValues
            val total = match?.get(3)?.toLongOrNull()
            if (total == null || total <= 0L || match[1].toLongOrNull() != 0L) return null
            return IosHttpRangeSource(url, headers, total).also { source ->
                source.window = result.body
                source.windowStart = 0L
            }
        }

        private val RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

        private class Answer(val status: Int, val contentRange: String?, val body: ByteArray)

        private fun fetch(url: String, headers: Map<String, String>, start: Long, endInclusive: Long): ByteArray? {
            val answer = request(url, headers, start, endInclusive) ?: return null
            if (answer.status != 206) return null
            val started = RANGE.matchEntire(answer.contentRange?.trim().orEmpty())?.groupValues?.get(1)?.toLongOrNull()
            return if (started == start) answer.body else null
        }

        private fun request(url: String, headers: Map<String, String>, start: Long, endInclusive: Long, timeoutSeconds: Double = 60.0): Answer? {
            val nativeRequest = NSMutableURLRequest(
                uRL = NSURL(string = url),
                cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
                timeoutInterval = timeoutSeconds,
            )
            nativeRequest.setHTTPMethod("GET")
            headers.forEach { (key, value) ->
                if (!key.equals("Range", true) && !key.equals("If-Range", true)) {
                    nativeRequest.setValue(value, forHTTPHeaderField = key)
                }
            }
            nativeRequest.setValue("bytes=$start-$endInclusive", forHTTPHeaderField = "Range")
            var result: Answer? = null
            val done = dispatch_semaphore_create(0)
            val task = NSURLSession.sharedSession.dataTaskWithRequest(nativeRequest) { data: NSData?, response, error ->
                val http = response as? NSHTTPURLResponse
                if (error == null && http != null) {
                    val size = data?.length?.toInt() ?: 0
                    val bytes = ByteArray(size)
                    if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), data!!.bytes, data.length) }
                    result = Answer(http.statusCode.toInt(), http.valueForHTTPHeaderField("Content-Range"), bytes)
                }
                dispatch_semaphore_signal(done)
            }
            task.resume()
            dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
            return result
        }
    }
}

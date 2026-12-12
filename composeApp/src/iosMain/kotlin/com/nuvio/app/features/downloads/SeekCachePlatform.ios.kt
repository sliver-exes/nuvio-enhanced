@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.posix.FILE

private const val CACHE_PREFIX = "seekcache-"
private const val CACHE_SUFFIX = ".cache"

internal actual object SeekCachePlatform {
    private val live = HashSet<String>()

    actual fun freeBytes(): Long = DownloadsStoragePlatform.getDeviceStorageStats().freeBytes

    actual fun create(name: String): SeekCacheFile? {
        val directory = seekCacheDirectoryPath()
        val manager = NSFileManager.defaultManager
        // A file left by a run that was killed is never read again.
        manager.contentsOfDirectoryAtPath(directory, error = null)?.filterIsInstance<String>()?.forEach { fileName ->
            if (fileName.startsWith(CACHE_PREFIX) && fileName.endsWith(CACHE_SUFFIX) && fileName !in live) {
                manager.removeItemAtPath("$directory/$fileName", null)
            }
        }
        val path = "$directory/$name$CACHE_SUFFIX"
        val writer = platform.posix.fopen(path, "w+b") ?: return null
        live += "$name$CACHE_SUFFIX"
        return PosixSeekCache(path, writer)
    }

    actual fun httpClient(): HttpClient = HttpClient(Darwin) {
        followRedirects = true
        expectSuccess = false
    }

    internal fun forget(fileName: String) {
        live -= fileName
    }
}

private class PosixSeekCache(private var currentPath: String, private val writer: CPointer<FILE>) : SeekCacheFile {
    override val path: String get() = currentPath

    override fun writeAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int) {
        if (platform.posix.fseeko(writer, offset, platform.posix.SEEK_SET) != 0) error("seek failed")
        val written = buffer.usePinned { platform.posix.fwrite(it.addressOf(bufferOffset), 1.convert(), length.convert(), writer) }
        if (written.toLong() != length.toLong()) error("short write")
        // Readers have their own handles: the bytes must reach the file before the window says they are there.
        platform.posix.fflush(writer)
    }

    override fun openReader(): GrowingFileReader? = FileGrowingReader(currentPath, currentPath)

    override fun close() {
        platform.posix.fclose(writer)
    }

    override fun delete() {
        SeekCachePlatform.forget(currentPath.substringAfterLast('/'))
        NSFileManager.defaultManager.removeItemAtPath(currentPath, null)
    }

    override fun moveToDownloadPart(fileName: String): Boolean {
        val moved = moveSeekCacheToPart(currentPath, fileName) ?: return false
        SeekCachePlatform.forget(currentPath.substringAfterLast('/'))
        currentPath = moved
        return true
    }
}

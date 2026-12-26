package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileSystemSize
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSNumber

actual object DownloadsStoragePlatform {
    /** Total and free space of the volume holding the download folder, falling back to the app's own volume. */
    actual fun getDeviceStorageStats(): DeviceStorageStats {
        val chosen = runCatching { withDownloadsDirectory { path -> volumeStats(path) } }.getOrNull()
        return chosen ?: internalVolumeStats()
    }

    /** Space on the app's own volume, where the seek cache lives whatever download folder is chosen. */
    internal fun internalVolumeStats(): DeviceStorageStats =
        runCatching { volumeStats(NSHomeDirectory()) }.getOrNull()
            ?: DeviceStorageStats(totalBytes = 0L, freeBytes = 0L)

    @OptIn(ExperimentalForeignApi::class)
    private fun volumeStats(path: String): DeviceStorageStats? {
        val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(path, null) ?: return null
        val total = (attrs[NSFileSystemSize] as? NSNumber)?.longLongValue ?: 0L
        val free = (attrs[NSFileSystemFreeSize] as? NSNumber)?.longLongValue ?: 0L
        if (total <= 0L) return null
        return DeviceStorageStats(
            totalBytes = total.coerceAtLeast(0L),
            freeBytes = free.coerceAtLeast(0L),
        )
    }
}

/** Bytes of the regular files under [path], for what the torrent engine already holds on disk. */
@OptIn(ExperimentalForeignApi::class)
internal fun iosDirectoryBytes(path: String): Long {
    val manager = NSFileManager.defaultManager
    val names = manager.subpathsOfDirectoryAtPath(path, null) ?: return 0L
    var total = 0L
    for (entry in names) {
        val name = entry as? String ?: continue
        val attributes = manager.attributesOfItemAtPath("$path/$name", null) ?: continue
        total += (attributes[NSFileSize] as? NSNumber)?.longLongValue ?: 0L
    }
    return total
}

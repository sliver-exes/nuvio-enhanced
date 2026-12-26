package com.nuvio.app.features.rclone

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual object RcloneFiles {
    private val root = "${NSHomeDirectory()}/Library/Application Support/NuvioRclone"

    private var excludedFromBackup = false

    /**
     * The index database (with its -wal and -shm files), rclone.conf and the saved state sit in this folder. A big
     * index must not count against the iCloud backup, and the config holds tokens, so the flag goes on the folder:
     * it covers everything inside, files created later included.
     */
    private fun excludeFromBackup() {
        if (excludedFromBackup) return
        excludedFromBackup = NSURL.fileURLWithPath(root)
            .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }

    actual fun directory(): String? {
        NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null)
        excludeFromBackup()
        return root
    }

    actual fun read(name: String): String? =
        NSString.stringWithContentsOfFile("$root/$name", NSUTF8StringEncoding, null)

    actual fun write(name: String, text: String): Boolean {
        NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null)
        excludeFromBackup()
        return NSString.create(string = text).writeToFile("$root/$name", true, NSUTF8StringEncoding, null)
    }

    actual fun delete(name: String) {
        NSFileManager.defaultManager.removeItemAtPath("$root/$name", null)
    }
}

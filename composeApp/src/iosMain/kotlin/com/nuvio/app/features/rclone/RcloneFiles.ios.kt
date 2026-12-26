package com.nuvio.app.features.rclone

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual object RcloneFiles {
    private val root = "${NSHomeDirectory()}/Library/Application Support/NuvioRclone"

    actual fun directory(): String? {
        NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null)
        return root
    }

    actual fun read(name: String): String? =
        NSString.stringWithContentsOfFile("$root/$name", NSUTF8StringEncoding, null)

    actual fun write(name: String, text: String): Boolean {
        NSFileManager.defaultManager.createDirectoryAtPath(root, true, null, null)
        return NSString.create(string = text).writeToFile("$root/$name", true, NSUTF8StringEncoding, null)
    }

    actual fun delete(name: String) {
        NSFileManager.defaultManager.removeItemAtPath("$root/$name", null)
    }
}

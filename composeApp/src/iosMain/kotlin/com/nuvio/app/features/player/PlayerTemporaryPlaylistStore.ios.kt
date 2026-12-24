package com.nuvio.app.features.player

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual fun writeTemporaryHlsPlaylist(playlistText: String): String? {
    val directory = NSTemporaryDirectory().trimEnd('/')
    val filename = "nuvio_player_quality_${NSUUID().UUIDString}.m3u8"
    val path = "$directory/$filename"
    val success = NSString.create(string = playlistText).writeToFile(
        path,
        atomically = true,
        encoding = NSUTF8StringEncoding,
        error = null,
    )
    return if (success) "file://$path" else null
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun deleteStaleTemporaryHlsPlaylists(maxAgeMs: Long) {
    val directory = NSTemporaryDirectory().trimEnd('/')
    val manager = NSFileManager.defaultManager
    val names = manager.contentsOfDirectoryAtPath(directory, null)?.filterIsInstance<String>() ?: return
    val cutoff = NSDate().timeIntervalSince1970 - maxAgeMs / 1000.0
    names.forEach { name ->
        if (!name.startsWith("nuvio_player_quality_") || !name.endsWith(".m3u8")) return@forEach
        val path = "$directory/$name"
        val modified = (manager.attributesOfItemAtPath(path, null)?.get(NSFileModificationDate) as? NSDate)
            ?.timeIntervalSince1970 ?: return@forEach
        if (modified < cutoff) manager.removeItemAtPath(path, null)
    }
}

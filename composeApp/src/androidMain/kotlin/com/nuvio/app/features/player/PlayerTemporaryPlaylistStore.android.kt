package com.nuvio.app.features.player

import java.io.File

internal actual fun writeTemporaryHlsPlaylist(playlistText: String): String? = runCatching {
    val file = File.createTempFile("nuvio_player_quality_", ".m3u8")
    file.writeText(playlistText)
    file.deleteOnExit()
    "file://${file.absolutePath}"
}.getOrNull()

internal actual fun deleteStaleTemporaryHlsPlaylists(maxAgeMs: Long) {
    runCatching {
        val directory = File(System.getProperty("java.io.tmpdir") ?: return)
        val cutoff = System.currentTimeMillis() - maxAgeMs
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith("nuvio_player_quality_") && file.name.endsWith(".m3u8") &&
                file.lastModified() < cutoff
            ) {
                file.delete()
            }
        }
    }
}

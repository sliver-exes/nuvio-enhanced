package com.nuvio.app.features.player

import java.io.File

private const val PREFIX = "nuvio_player_quality_"
private const val SUFFIX = ".m3u8"
private const val MAX_AGE_MS = 6L * 60 * 60 * 1000

internal actual fun writeTemporaryHlsPlaylist(playlistText: String): String? = runCatching {
    val file = File.createTempFile(PREFIX, SUFFIX)
    purgeOldPlaylists(file.parentFile, keep = file)
    file.writeText(playlistText)
    file.deleteOnExit()
    "file://${file.absolutePath}"
}.getOrNull()

// deleteOnExit never fires on Android, so stale playlists (which hold stream URLs) are removed here.
private fun purgeOldPlaylists(dir: File?, keep: File) {
    val cutoff = System.currentTimeMillis() - MAX_AGE_MS
    dir?.listFiles()?.forEach { candidate ->
        if (candidate != keep &&
            candidate.name.startsWith(PREFIX) &&
            candidate.name.endsWith(SUFFIX) &&
            candidate.lastModified() < cutoff
        ) {
            candidate.delete()
        }
    }
}

package com.nuvio.app.features.livetv

import com.nuvio.app.core.storage.ProfileScopedKey

/** Durable app storage for the text of playlists imported from a file (not the evictable cache). */
internal expect object LiveTvLocalPlaylistFiles {
    fun read(name: String): String?
    fun write(name: String, text: String): Boolean
    fun delete(name: String)
}

private const val LocalPlaylistReferencePrefix = "nuvio-file:"
private val safeLocalPlaylistFileName = Regex("[A-Za-z0-9._-]+")

/** File name for one playlist of the active profile. */
internal fun localPlaylistFileName(playlistId: String): String =
    ProfileScopedKey.of("local_" + playlistId.map { if (it.isLetterOrDigit() && it.code < 128) it else '_' }.joinToString("")) + ".m3u"

internal fun localPlaylistReference(fileName: String): String = LocalPlaylistReferencePrefix + fileName

/** The file name when [source] is a reference written by [localPlaylistReference], else null. */
internal fun parseLocalPlaylistReference(source: String): String? =
    source.removePrefix(LocalPlaylistReferencePrefix)
        .takeIf { source.startsWith(LocalPlaylistReferencePrefix) && safeLocalPlaylistFileName.matches(it) }

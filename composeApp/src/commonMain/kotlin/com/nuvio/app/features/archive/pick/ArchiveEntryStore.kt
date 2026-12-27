package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchivePlanHandoff
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveVideoPlan
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.singleVideoEntry
import com.nuvio.app.features.downloads.ArchiveSubtitleText
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private class StoredSubtitle(val name: String, val extension: String, val language: String, val text: String)

/** Subtitles of an archive entry travel with its download and are saved beside the finished video. */
internal object ArchiveEntrySubtitles {
    private val json = Json { ignoreUnknownKeys = true }
    private fun key(id: String) = "archive_entry_subs_$id"

    fun stash(downloadId: String, subs: List<ArchiveSubtitleText>) {
        if (subs.isEmpty()) return
        val stored = subs.map { StoredSubtitle(it.name, it.extension, it.language, it.text) }
        DownloadsSettingsStorage.saveString(key(downloadId), json.encodeToString(stored))
    }

    /** One string read for a normal download; the rest only when subtitles were stashed. */
    fun afterDownload(downloadId: String, videoUri: String) {
        val raw = DownloadsSettingsStorage.loadString(key(downloadId))?.takeIf { it.isNotEmpty() }
        ArchivePlanHandoff.clear(downloadId)
        if (raw == null) return
        val stored = runCatching { json.decodeFromString<List<StoredSubtitle>>(raw) }.getOrNull()
        // Cleared after the save: an app kill in between used to lose the subtitles for good.
        if (stored != null) {
            DownloadSubtitles.saveArchiveTracks(videoUri, stored.map { ArchiveSubtitleText(it.name, it.extension, it.language, it.text) })
        }
        DownloadsSettingsStorage.saveString(key(downloadId), "")
    }

    /** A download was cancelled or removed: what was stashed for it goes. One string read when nothing was. */
    fun discard(downloadId: String) {
        if (DownloadsSettingsStorage.loadString(key(downloadId)).isNullOrEmpty()) return
        DownloadsSettingsStorage.saveString(key(downloadId), "")
    }

    /**
     * Extract-to-play of a local single-video archive: saves its matched subtitles beside [videoUri]. Runs
     * before the archive is deleted. Works for every registered format.
     */
    fun saveFromLocalArchive(archiveUri: String, videoUri: String) {
        runCatching {
            val source = ArchivePlatform.openLocalSource(archiveUri) ?: return
            try {
                val session = ArchiveExtractors.open(source) ?: return
                try {
                    val entries = session.listing.entries
                    val video = singleVideoEntry(entries) ?: return
                    val texts = ArchiveSubtitleMatcher.match(video, entries).mapNotNull { match ->
                        if (match.entry.uncompressedSize !in 1..(2L * 1024 * 1024)) return@mapNotNull null
                        val mem = MemoryArchiveOutput()
                        if (session.extract(match.entry, mem) !is ExtractResult.Success) return@mapNotNull null
                        val text = mem.text(match.language) ?: return@mapNotNull null
                        ArchiveSubtitleText(match.entry.name, match.entry.extension.ifEmpty { "srt" }, match.language ?: "und", text)
                    }
                    DownloadSubtitles.saveArchiveTracks(videoUri, texts)
                } finally {
                    // Every way out closes the native reader (an early return or a failing extract used to leak it).
                    session.close()
                }
            } finally {
                source.close()
            }
        }
    }
}

/** Subtitle files written for in-place playback. Removed when the player closes, and swept at app start. */
internal object ArchiveSubtitleTemp {
    private const val KEY = "archive_sub_temp"
    private val lock = SynchronizedObject()

    fun track(uris: List<String>) {
        if (uris.isEmpty()) return
        synchronized(lock) { write(read() + uris) }
    }

    fun release(uris: List<String>) {
        if (uris.isEmpty()) return
        synchronized(lock) {
            uris.forEach { ArchivePlatform.deleteFile(it) }
            write(read() - uris.toSet())
        }
    }

    /** Deletes what an earlier run left behind. One string read when nothing is left. */
    fun sweep() {
        synchronized(lock) {
            val stale = read()
            if (stale.isEmpty()) return
            stale.forEach { ArchivePlatform.deleteFile(it) }
            write(emptyList())
        }
    }

    private fun read(): List<String> = DownloadsSettingsStorage.loadString(KEY).orEmpty().split('\n').filter { it.isNotBlank() }
    private fun write(uris: List<String>) = DownloadsSettingsStorage.saveString(KEY, uris.joinToString("\n"))
}

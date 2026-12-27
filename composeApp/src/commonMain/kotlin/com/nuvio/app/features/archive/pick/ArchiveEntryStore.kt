package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveVideoPlan
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.singleVideoEntry
import com.nuvio.app.features.downloads.ArchiveSubtitleText
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The entry plan of a download that fetches one video out of an archive. Part A's scheduler reads it with
 * [ArchiveEntryPlans.get] at the start of a transfer (see PART-C.md, Requests).
 */
internal object ArchiveEntryPlans {
    private val json = Json { ignoreUnknownKeys = true }
    private fun key(id: String) = "archive_entry_plan_$id"

    fun put(downloadId: String, plan: ArchiveVideoPlan) {
        DownloadsSettingsStorage.saveString(key(downloadId), json.encodeToString(plan))
    }

    fun get(downloadId: String): ArchiveVideoPlan? =
        DownloadsSettingsStorage.loadString(key(downloadId))?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { json.decodeFromString<ArchiveVideoPlan>(it) }.getOrNull() }

    fun clear(downloadId: String) = DownloadsSettingsStorage.saveString(key(downloadId), "")
}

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
        DownloadsSettingsStorage.saveString(key(downloadId), "")
        ArchiveEntryPlans.clear(downloadId)
        if (raw == null) return
        val stored = runCatching { json.decodeFromString<List<StoredSubtitle>>(raw) }.getOrNull() ?: return
        DownloadSubtitles.saveArchiveTracks(videoUri, stored.map { ArchiveSubtitleText(it.name, it.extension, it.language, it.text) })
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
                val entries = session.listing.entries
                val video = singleVideoEntry(entries) ?: return
                val texts = ArchiveSubtitleMatcher.match(video, entries).mapNotNull { match ->
                    if (match.entry.uncompressedSize !in 1..(2L * 1024 * 1024)) return@mapNotNull null
                    val mem = MemoryArchiveOutput()
                    if (session.extract(match.entry, mem) !is ExtractResult.Success) return@mapNotNull null
                    ArchiveSubtitleText(match.entry.name, match.entry.extension.ifEmpty { "srt" }, match.language ?: "und", mem.text())
                }
                DownloadSubtitles.saveArchiveTracks(videoUri, texts)
                session.close()
            } finally {
                source.close()
            }
        }
    }
}

/** Subtitle files written for in-place playback. Removed when the player closes, and swept at app start. */
internal object ArchiveSubtitleTemp {
    private const val KEY = "archive_sub_temp"
    private val lock = Any()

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

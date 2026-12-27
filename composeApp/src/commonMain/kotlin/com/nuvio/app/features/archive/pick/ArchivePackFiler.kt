package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveSettings
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.ExtractedVideo
import com.nuvio.app.features.archive.isVideoFileName
import com.nuvio.app.features.archive.zip.ZipDirectory
import com.nuvio.app.features.archive.zip.ZipSession
import com.nuvio.app.features.downloads.ArchiveSubtitleText
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * What the user ticked in the peek sheet for an archive download, kept until the archive has finished
 * downloading; then [afterDownload] unpacks those entries and files them as the series' episodes.
 */
internal object ArchivePackFiler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun key(downloadId: String) = "archive_pack_pick_$downloadId"

    fun remember(downloadId: String, indices: List<Int>) {
        DownloadsSettingsStorage.saveString(key(downloadId), indices.joinToString(","))
    }

    private fun picks(downloadId: String): Set<Int>? =
        DownloadsSettingsStorage.loadString(key(downloadId))
            ?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet()?.takeIf { it.isNotEmpty() }

    /** Free for ordinary downloads: a file named like a video returns before any storage read. */
    fun afterDownload(item: DownloadItem, uri: String) {
        val name = ArchivePlatform.fileName(uri)
        if (name.isBlank() || isVideoFileName(name)) return
        val chosen = picks(item.id) ?: return
        scope.launch { runCatching { file(item, uri, chosen) } }
    }

    private fun file(item: DownloadItem, uri: String, chosen: Set<Int>) {
        val source = ArchivePlatform.openLocalSource(uri) ?: return
        try {
            val directory = ZipDirectory.read(source)
            val session = ZipSession(source, directory)
            val all = session.listing.entries
            val state = ArchivePickerState.from(all).withSelection(chosen)
            val plan = ArchivePackPlan.build(state, item.title)
            var itemRepointed = false
            var allDone = true
            val videos = plan.filter { it.season != null || ArchiveJunkRules.classify(it.entry) == ArchiveEntryKind.Video }
            // The archive's own record takes its own episode (or the first one); the others are filed new.
            val own = videos.firstOrNull { it.season == item.seasonNumber && it.episode == item.episodeNumber } ?: videos.firstOrNull()
            for (p in videos.sortedBy { if (it === own) 1 else 0 }) {
                val out = ArchivePlatform.createOutput(uri, p.fileName)
                if (out == null) { allDone = false; continue }
                val result = session.extract(p.entry, out, ArchiveCancel.Never)
                if (result !is ExtractResult.Success) { out.abort(); allDone = false; continue }
                val videoUri = out.commit()
                saveSubtitles(session, all, p.entry, videoUri)
                if (p === own) {
                    DownloadsRepository.repointToExtractedVideo(item.id, ExtractedVideo(videoUri, p.fileName, result.bytesWritten))
                    itemRepointed = true
                } else if (p.season != null && p.episode != null) {
                    DownloadsRepository.addExtractedEpisode(item, p.season, p.episode, p.fileName, videoUri, result.bytesWritten)
                }
            }
            DownloadsSettingsStorage.saveString(key(item.id), "")
            if (allDone && itemRepointed && ArchiveSettings.current().shouldDelete(source.length)) ArchivePlatform.deleteFile(uri)
        } finally {
            source.close()
        }
    }

    private fun saveSubtitles(session: ZipSession, all: List<ArchiveEntry>, video: ArchiveEntry, videoUri: String) {
        val texts = ArchiveSubtitleMatcher.match(video, all).mapNotNull { match ->
            val mem = MemoryArchiveOutput()
            if (session.extract(match.entry, mem, ArchiveCancel.Never) !is ExtractResult.Success) return@mapNotNull null
            ArchiveSubtitleText(match.entry.name, match.entry.extension.ifEmpty { "srt" }, match.language ?: "und", mem.text())
        }
        DownloadSubtitles.saveArchiveTracks(videoUri, texts)
    }
}

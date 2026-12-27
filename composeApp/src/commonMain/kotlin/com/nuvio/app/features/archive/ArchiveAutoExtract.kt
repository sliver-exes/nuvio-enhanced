package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Unpacks a finished download that turned out to be a zip of one video, when the setting is on. */
internal object ArchiveAutoExtract {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Cheap for ordinary downloads: a file named like a video returns at once, with no read. Only a file whose
     * name is not a video (an archive saved under its own name) is opened and sniffed.
     */
    fun afterDownload(downloadId: String, title: String, localFileUri: String) {
        val name = ArchivePlatform.fileName(localFileUri)
        if (name.isBlank() || isVideoFileName(name)) return
        scope.launch {
            if (!ArchiveSettings.current().autoExtract) return@launch
            val head = ArchivePlatform.readHead(localFileUri, SNIFF_BYTES)
            if (ArchiveExtractors.forHeader(head) == null) return@launch
            val source = ArchivePlatform.openLocalSource(localFileUri) ?: return@launch
            val hasVideo = try {
                runCatching { peekVideoPlan(source) != null }.getOrDefault(false)
            } finally {
                source.close()
            }
            if (!hasVideo) return@launch
            ArchiveJobs.start(
                ArchiveExtractRequest(
                    downloadId = downloadId,
                    title = title,
                    archiveUri = localFileUri,
                    onExtracted = { video -> DownloadsRepository.repointToExtractedVideo(downloadId, video) },
                ),
            )
        }
    }
}

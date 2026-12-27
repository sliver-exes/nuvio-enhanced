package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Unpacks a finished download that turned out to be a zip of one video, when the setting is on. */
internal object ArchiveAutoExtract {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Cheap for ordinary downloads: a file named like a video returns after the name check, with no read. Only a file whose
     * name is not a video (an archive saved under its own name) is opened and sniffed.
     */
    fun afterDownload(downloadId: String, title: String, localFileUri: String) {
        scope.launch {
            // fileName can be a ContentResolver query (SAF), so it runs here and not on the caller's (main) thread.
            val name = ArchivePlatform.fileName(localFileUri)
            if (name.isBlank() || isVideoFileName(name)) return@launch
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
            val owner = ProfileRepository.activeProfileId
            ArchiveJobs.start(
                ArchiveExtractRequest(
                    downloadId = downloadId,
                    title = title,
                    archiveUri = localFileUri,
                    profileId = owner,
                    onExtracted = { video -> DownloadsRepository.repointToExtractedVideo(downloadId, video, owner) },
                ),
            )
        }
    }
}

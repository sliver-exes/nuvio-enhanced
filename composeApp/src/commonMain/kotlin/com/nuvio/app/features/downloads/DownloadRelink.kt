package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ARCHIVE_EXTENSIONS
import com.nuvio.app.features.archive.ExtractedVideo
import com.nuvio.app.features.archive.VIDEO_EXTENSIONS

/** The record after its archive was unpacked: the same fields a finished download sets, pointing at the video; the file name follows the video, see [DownloadsRepository.repointToExtractedVideo]. */
internal fun DownloadItem.repointedTo(video: ExtractedVideo, nowMs: Long): DownloadItem = copy(
    localFileUri = video.uri,
    fileName = video.fileName,
    downloadedBytes = video.bytes,
    totalBytes = video.bytes,
    updatedAtEpochMs = nowMs,
)

/**
 * Names the unpacked video of an archive saved as [archiveName] can have ("Show.zip" gives "Show.mkv",
 * "Show.mp4", ...), the same rule the extraction names its output by. Empty when [archiveName] is no archive.
 */
internal fun extractedVideoNameCandidates(archiveName: String): List<String> {
    val extension = archiveName.substringAfterLast('.', "").lowercase()
    if (extension !in ARCHIVE_EXTENSIONS) return emptyList()
    val base = archiveName.substringBeforeLast('.')
    return VIDEO_EXTENSIONS.sorted().map { "$base.$it" }
}

/**
 * Whether one unreadable record means the whole download folder is unreadable. A record whose file is gone while
 * another finished download in the same kind of location still plays is just a missing file.
 */
internal fun folderAccessLost(
    item: DownloadItem,
    all: List<DownloadItem>,
    resolves: (DownloadItem) -> Boolean,
): Boolean {
    fun DownloadItem.inPickedFolder() =
        status == DownloadStatus.Completed && localFileUri?.startsWith("content:", ignoreCase = true) == true
    if (!item.inPickedFolder() || resolves(item)) return false
    return all.none { it.id != item.id && it.inPickedFolder() && resolves(it) }
}

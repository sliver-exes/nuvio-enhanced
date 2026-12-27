package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ARCHIVE_EXTENSIONS
import com.nuvio.app.features.archive.ExtractedVideo
import com.nuvio.app.features.archive.SiblingFile
import com.nuvio.app.features.archive.hasArchiveExtension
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

/** A finished record whose file is gone and that looks like an unpacked archive: the only kind worth a relink. */
internal fun DownloadItem.mayNeedRelink(): Boolean =
    status == DownloadStatus.Completed && localFileUri != null &&
        (extractedVideoNameCandidates(fileName).isNotEmpty() || hasArchiveExtension(localFileUri))

/**
 * The video an old unpack left next to its archive, for a record that lost its file. Only a file of the record's own
 * folder ([siblings] is that folder's listing), that no record owns (by uri or by name), and whose size is the one the
 * record holds. With no known size the record stays unlinked.
 */
internal fun pickRelink(
    archiveName: String,
    totalBytes: Long?,
    siblings: List<SiblingFile>,
    ownedUris: Set<String>,
    ownedNames: Set<String>,
): SiblingFile? {
    val size = totalBytes?.takeIf { it > 0L } ?: return null
    val names = extractedVideoNameCandidates(archiveName).mapTo(HashSet()) { it.lowercase() }
    return siblings.firstOrNull {
        it.name.lowercase() in names && it.uri !in ownedUris && it.name !in ownedNames && it.size == size
    }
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

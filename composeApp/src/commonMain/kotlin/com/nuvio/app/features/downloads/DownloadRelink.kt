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
 * A 4.1.0 record that lost its link holds the ARCHIVE's size: the Android scheduler gave the load back the archive's
 * old transfer record (v4.1.0 AndroidDownloadScheduler.kt:151 `transfer.item`), over the repoint that had stored the
 * video's size (v4.1.0 DownloadsRepository.kt:1030-1031). So the video matches when it is the record's size, or is
 * no bigger than the archive and at least 95% of it (a stored zip is the video plus a little).
 */
internal fun sizeFitsRecord(videoBytes: Long, recordBytes: Long): Boolean =
    videoBytes == recordBytes || (videoBytes in 1..recordBytes && videoBytes * 100 >= recordBytes * 95)

/**
 * The video an old unpack left next to its archive, for a record that lost its file. Only a file of the record's own
 * folder ([siblings] is that folder's listing), that no record owns (by uri or by name), and whose size fits the
 * record's ([sizeFitsRecord]). With no known size the record stays unlinked.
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
        it.name.lowercase() in names && it.uri !in ownedUris && it.name !in ownedNames && sizeFitsRecord(it.size, size)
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

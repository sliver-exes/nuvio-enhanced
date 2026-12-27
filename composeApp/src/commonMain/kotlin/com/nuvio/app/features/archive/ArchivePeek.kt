package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZIP_METHOD_DEFLATE
import com.nuvio.app.features.archive.zip.ZIP_METHOD_STORED
import com.nuvio.app.features.archive.zip.ZipDirectory
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.archive.zip.ZipEntryRecord
import com.nuvio.app.features.archive.zip.detectEntryMapping
import com.nuvio.app.features.archive.zip.isRandomAccess
import com.nuvio.app.features.archive.zip.toEntry
import kotlinx.serialization.Serializable

/**
 * What a peek at an archive's directory found out about its one video: enough to download just that entry
 * and to resume it later. Stored in the download's transfer record, so it is serializable.
 */
@Serializable
internal data class ArchiveVideoPlan(
    val entryName: String,
    val entryIndex: Int,
    val method: Int,
    val crc32: Long,
    val mapping: ZipEntryMapping,
    /** Size of the whole archive, for "archive is X GB, video is Y GB" messages. */
    val archiveLength: Long,
    /** Container format; anything but zip is read through the extractor registry ([mapping] is then a placeholder). */
    val format: ArchiveFormat = ArchiveFormat.Zip,
) {
    val videoSize: Long get() = when (mapping) {
        is ZipEntryMapping.Plain -> mapping.size
        is ZipEntryMapping.StoredBlocks -> mapping.size
        is ZipEntryMapping.Compressed -> mapping.size
    }
    val randomAccess: Boolean get() = mapping.isRandomAccess
}

/** The first zip entry list and the plan for its video, from a peek. */
internal class ArchivePeek(
    val directory: ZipDirectory,
    val entries: List<ArchiveEntry>,
    /** Null when the archive has no single readable video entry. */
    val video: ArchiveVideoPlan?,
)

/**
 * Peeks at a zip through [source]: reads the tail for the directory, and when exactly one video entry
 * exists, its local header (and a few block headers) for the mapping. Costs 2 to 4 small reads, so for
 * a remote archive that is a handful of Range requests, not a download.
 */
internal fun peekZip(source: ArchiveByteSource): ArchivePeek {
    val directory = ZipDirectory.read(source)
    val entries = directory.entries.map(ZipEntryRecord::toEntry)
    val video = singleVideoEntry(entries)
        ?.let { directory.entries[it.index] }
        ?.takeIf { it.method == ZIP_METHOD_STORED || it.method == ZIP_METHOD_DEFLATE }
        ?.let { record ->
            ArchiveVideoPlan(
                entryName = record.name,
                entryIndex = record.index,
                method = record.method,
                crc32 = record.crc32,
                mapping = detectEntryMapping(source, record),
                archiveLength = source.length,
            )
        }
    return ArchivePeek(directory, entries, video)
}

/**
 * Plan for the single video of any registered archive format behind [source]. Zip keeps its exact mapping;
 * other formats get a placeholder mapping and are always read sequentially by their extractor. Null when the
 * format is unknown, unreadable or has no single video.
 */
internal fun peekVideoPlan(source: ArchiveByteSource): ArchiveVideoPlan? {
    val extractor = ArchiveExtractors.forHeader(readSourceHead(source)) ?: return null
    if (extractor.format == ArchiveFormat.Zip) {
        return runCatching { peekZip(source).video }.getOrNull()?.takeIf { it.videoSize > 0L }
    }
    val session = runCatching { extractor.open(source) }.getOrNull() ?: return null
    val entry = singleVideoEntry(session.listing.entries) ?: return null
    if (entry.uncompressedSize <= 0L || entry.isEncrypted) return null
    return ArchiveVideoPlan(
        entryName = entry.path,
        entryIndex = entry.index,
        method = 0,
        crc32 = entry.crc32 ?: 0L,
        mapping = ZipEntryMapping.Compressed(0L, entry.compressedSize, entry.uncompressedSize),
        archiveLength = source.length,
        format = extractor.format,
    )
}

/** The first [SNIFF_BYTES] of [source] (fewer when it is shorter). */
internal fun readSourceHead(source: ArchiveByteSource): ByteArray {
    val header = ByteArray(minOf(SNIFF_BYTES.toLong(), source.length).toInt())
    var read = 0
    while (read < header.size) {
        val n = source.readAt(read.toLong(), header, read, header.size - read)
        if (n <= 0) break
        read += n
    }
    return header.copyOf(read)
}

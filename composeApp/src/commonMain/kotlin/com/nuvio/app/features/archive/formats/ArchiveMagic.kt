package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.sniffContent

/**
 * The formats this module reads through libarchive. There is one sniffer, [sniffContent] (ContentSniffer.kt); this only
 * narrows its answer to those formats (zip has its own reader, video containers are not archives). Names never decide:
 * a `.mkv.zip` and a `.rar` renamed `.mp4` are told by bytes.
 */
internal object ArchiveMagic {
    /** The format of [header] (the first bytes of the file; 512 are enough, 8 KB is what the registry passes), or null. */
    fun detect(header: ByteArray): ArchiveFormat? =
        sniffContent(header).takeIf { it.isArchive && it != ArchiveFormat.Zip }
}

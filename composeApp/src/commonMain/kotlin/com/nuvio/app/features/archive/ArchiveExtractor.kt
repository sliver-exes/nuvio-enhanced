package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipArchiveExtractor
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * One archive reader. Part A ships [com.nuvio.app.features.archive.zip.ZipArchiveExtractor]; Part B adds
 * libarchive-backed ones. An instance is created per opened archive and closed by the caller.
 */
internal interface ArchiveExtractor {
    val format: ArchiveFormat

    /** True when this extractor can read data that starts with [header] (the first 8 KB of the source). */
    fun canRead(header: ByteArray): Boolean

    /**
     * Lists the entries of [source]. Reads as little as the format allows (a zip needs only its tail).
     * Throws [ArchiveFormatException] when it is not this format.
     */
    fun open(source: ArchiveByteSource, password: ArchivePasswordProvider? = null): ArchiveSession
}

/** An opened archive. */
internal interface ArchiveSession {
    val listing: ArchiveListing

    /**
     * Extracts [entry] into [output], starting at the output's current length when the extractor can
     * resume ([ArchiveListing.randomAccess] and a plain stored layout), otherwise from the start.
     * Verifies the entry checksum. Does not commit or abort the output; the caller does.
     */
    fun extract(
        entry: ArchiveEntry,
        output: ArchiveOutput,
        cancel: ArchiveCancel = ArchiveCancel.Never,
        onProgress: (ExtractProgress) -> Unit = {},
    ): ExtractResult

    fun close()
}

/** Registry: first extractor whose [ArchiveExtractor.canRead] accepts the header wins. */
internal object ArchiveExtractors {
    private val lock = SynchronizedObject()
    // Zip has its own reader; the libarchive readers (rar, 7z, tar, compressed tars) load no native code until they open a file.
    private val extractors = ArrayList<ArchiveExtractor>().apply {
        add(ZipArchiveExtractor())
        addAll(com.nuvio.app.features.archive.formats.libArchiveExtractors())
    }

    fun register(extractor: ArchiveExtractor) {
        synchronized(lock) {
            extractors.removeAll { it.format == extractor.format }
            extractors.add(extractor)
        }
    }

    fun forHeader(header: ByteArray): ArchiveExtractor? = synchronized(lock) {
        extractors.firstOrNull { it.canRead(header) }
    }

    fun forFormat(format: ArchiveFormat): ArchiveExtractor? = synchronized(lock) {
        extractors.firstOrNull { it.format == format }
    }

    /** Sniffs [source] and opens it with the matching extractor; null when no extractor reads this format. */
    fun open(source: ArchiveByteSource, password: ArchivePasswordProvider? = null): ArchiveSession? {
        val header = ByteArray(minOf(8192L, source.length).toInt())
        var read = 0
        while (read < header.size) {
            val n = source.readAt(read.toLong(), header, read, header.size - read)
            if (n <= 0) break
            read += n
        }
        val extractor = forHeader(header.copyOf(read)) ?: return null
        return extractor.open(source, password)
    }
}

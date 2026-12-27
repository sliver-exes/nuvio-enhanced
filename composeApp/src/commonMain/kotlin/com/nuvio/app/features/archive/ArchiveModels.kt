package com.nuvio.app.features.archive

/*
 * Archive module (Part A). Package layout, all under com.nuvio.app.features.archive:
 *
 *   ArchiveModels.kt      data types below (stable contract for Parts B and C)
 *   ArchiveExtractor.kt   ArchiveExtractor interface and ArchiveExtractors registry
 *   ContentSniffer.kt     magic-byte detection and naming by inner video
 *   Crc32.kt              CRC-32 (incl. combine)
 *   zip/                  ZipDirectory, ZipEntryLayout, ZipArchiveExtractor (commonMain zip reader)
 *   RawInflater.kt        expect class; actuals in androidMain / iosMain
 *   ArchiveRangeServer.kt loopback Range proxy ("Play without extracting")
 *   ArchiveExtractionJob.kt extract-to-play job, space check, progress
 *   ArchiveSettings.kt    auto-extract, delete-after, keep-under settings
 *
 * Part B registers further extractors (rar, 7z, tar, ...) with [ArchiveExtractors.register].
 * Part C reads listings through [ArchiveExtractors.open] and extracts chosen entries.
 */

/** Container formats recognised by content sniffing (never by file name). */
internal enum class ArchiveFormat(val isArchive: Boolean) {
    Zip(true),
    Rar4(true),
    Rar5(true),
    SevenZip(true),
    Tar(true),
    Gzip(true),
    Xz(true),
    Zstd(true),
    Bzip2(true),

    /** Not an archive: a video or audio container, a page, or something unknown. */
    Matroska(false),
    Mp4(false),
    MpegTs(false),
    Avi(false),
    Flv(false),
    Ogg(false),
    Unknown(false),
}

/** One file or directory inside an archive. Sizes are -1 when the format does not say. */
internal data class ArchiveEntry(
    /** Index in the archive's own order; stable for one opened archive. */
    val index: Int,
    /** Path inside the archive, with '/' separators and no leading slash. */
    val path: String,
    val isDirectory: Boolean,
    val uncompressedSize: Long,
    val compressedSize: Long,
    /** CRC-32 of the uncompressed data, or null when the format has none (verify by the format's own check). */
    val crc32: Long?,
    val isEncrypted: Boolean = false,
    /** Modification time, milliseconds since the epoch, or 0 when unknown. */
    val modifiedEpochMs: Long = 0L,
) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
}

/** What an opened archive contains. [solid] means entries must be decoded in order (7z, solid rar). */
internal data class ArchiveListing(
    val format: ArchiveFormat,
    val entries: List<ArchiveEntry>,
    val solid: Boolean = false,
    /** True when [ArchiveExtractor.openEntry] can start at any byte offset without decoding the earlier ones. */
    val randomAccess: Boolean = false,
    val comment: String? = null,
)

/**
 * Blocking random-access input. Implementations: a local file, a SAF document, or HTTP Range reads of a
 * remote archive. Calls come from worker threads, never the main thread.
 */
internal interface ArchiveByteSource {
    /** Total size in bytes. */
    val length: Long

    /** Reads up to [count] bytes at [offset] into [buffer]; returns the count read, or -1 at the end. */
    fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int

    fun close()
}

/** Where extracted bytes go. Positional so a resumed or parallel writer can continue in place. */
internal interface ArchiveOutput {
    /** Bytes written so far (the length of the output file). */
    val length: Long

    fun write(buffer: ByteArray, offset: Int, count: Int)

    /** Cuts the output back to [size] bytes. */
    fun truncate(size: Long)

    /** Reads back [count] bytes at [offset] (for CRC checks of a resumed output). */
    fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int

    /** Flushes and makes the output visible under its final name; returns its URI. */
    fun commit(): String

    /** Discards the partial output. */
    fun abort()

    /** Closes the file handle and keeps the partial output on disk, for a pause or a stop that resumes later. */
    fun release() {}
}

/** Supplies a password when an entry or the archive is encrypted. Return null to give up. */
internal fun interface ArchivePasswordProvider {
    /** Called from a worker thread; may block while the user types. [attempt] starts at 1. */
    fun password(archiveName: String, attempt: Int): String?
}

internal data class ExtractProgress(
    val entryIndex: Int,
    val bytesDone: Long,
    /** Uncompressed size of the entry, or -1 when unknown. */
    val bytesTotal: Long,
)

internal sealed interface ExtractResult {
    /** The entry was written and its checksum matched (or the format has none, then [crcChecked] is false). */
    data class Success(
        val bytesWritten: Long,
        val crc32: Long?,
        val crcChecked: Boolean,
    ) : ExtractResult

    /** Data did not match its checksum; the output was aborted and the archive left untouched. */
    data class CrcMismatch(val expected: Long, val actual: Long) : ExtractResult

    data class PasswordRequired(val wrongPassword: Boolean) : ExtractResult

    data class Unsupported(val reason: String) : ExtractResult

    data class Failed(val message: String, val cause: Throwable? = null) : ExtractResult

    data object Cancelled : ExtractResult
}

internal open class ArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The bytes are not a valid archive of the claimed format. */
internal class ArchiveFormatException(message: String) : ArchiveException(message)

/** Cooperative cancel flag checked between chunks. */
internal fun interface ArchiveCancel {
    fun isCancelled(): Boolean

    companion object {
        val Never = ArchiveCancel { false }
    }
}

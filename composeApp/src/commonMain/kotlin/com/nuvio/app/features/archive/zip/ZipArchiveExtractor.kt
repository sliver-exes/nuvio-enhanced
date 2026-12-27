package com.nuvio.app.features.archive.zip

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveExtractor
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchiveFormatException
import com.nuvio.app.features.archive.ArchiveListing
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.archive.ArchiveSession
import com.nuvio.app.features.archive.Crc32
import com.nuvio.app.features.archive.ExtractProgress
import com.nuvio.app.features.archive.ExtractResult

/** Reads zip and zip64 archives (stored and deflate; encrypted entries are reported, not read). */
internal class ZipArchiveExtractor : ArchiveExtractor {
    override val format: ArchiveFormat = ArchiveFormat.Zip

    override fun canRead(header: ByteArray): Boolean =
        header.size >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() && header[3] == 0x04.toByte() ||
                header[2] == 0x05.toByte() && header[3] == 0x06.toByte())

    override fun open(source: ArchiveByteSource, password: ArchivePasswordProvider?): ArchiveSession =
        ZipSession(source, ZipDirectory.read(source))
}

internal class ZipSession(
    private val source: ArchiveByteSource,
    val directory: ZipDirectory,
) : ArchiveSession {
    private val records = directory.entries

    override val listing: ArchiveListing = ArchiveListing(
        format = ArchiveFormat.Zip,
        entries = records.map { it.toEntry() },
        solid = false,
        randomAccess = true,
        comment = directory.comment.takeIf { it.isNotEmpty() },
    )

    override fun extract(
        entry: ArchiveEntry,
        output: ArchiveOutput,
        cancel: ArchiveCancel,
        onProgress: (ExtractProgress) -> Unit,
    ): ExtractResult {
        val record = records.getOrNull(entry.index) ?: return ExtractResult.Failed("No such entry")
        if (record.isEncrypted) return ExtractResult.PasswordRequired(wrongPassword = false)
        if (record.method != ZIP_METHOD_STORED && record.method != ZIP_METHOD_DEFLATE) {
            return ExtractResult.Unsupported("Zip compression method ${record.method}")
        }
        return try {
            extractRecord(record, output, cancel, onProgress)
        } catch (error: ArchiveFormatException) {
            ExtractResult.Failed(error.message ?: "Corrupt archive", error)
        }
    }

    private fun extractRecord(
        record: ZipEntryRecord,
        output: ArchiveOutput,
        cancel: ArchiveCancel,
        onProgress: (ExtractProgress) -> Unit,
    ): ExtractResult {
        val mapping = detectEntryMapping(source, record)
        val plan = planEntryResume(mapping, output.length)
        if (output.length != plan.truncateTo) output.truncate(plan.truncateTo)
        val seed = Crc32()
        if (plan.needsCrcReadback) crcOfOutput(output, plan.rawStart, seed, cancel)?.let { return it }
        var written = output.length
        val decoder = EntryDecoder(
            method = if (mapping is ZipEntryMapping.Plain) ZIP_METHOD_STORED else ZIP_METHOD_DEFLATE,
            expectedSize = record.uncompressedSize,
            skipOutput = plan.skipOutput,
            initialCrc = seed,
        ) { buffer, offset, count ->
            output.write(buffer, offset, count)
            written += count
        }
        decoder.baseOutput = plan.rawStart
        try {
            val end = mapping.archiveEnd()
            val buffer = ByteArray(256 * 1024)
            var position = plan.archiveStart
            var lastReport = -1L
            while (position < end && !decoder.isComplete) {
                if (cancel.isCancelled()) return ExtractResult.Cancelled
                val want = minOf(buffer.size.toLong(), end - position).toInt()
                val read = source.readAt(position, buffer, 0, want)
                if (read <= 0) throw ArchiveFormatException("Archive ended early at $position")
                decoder.accept(buffer, 0, read)
                position += read
                if (written - lastReport >= 1L shl 20) {
                    lastReport = written
                    onProgress(ExtractProgress(record.index, written, record.uncompressedSize))
                }
            }
            val actual = decoder.finish()
            onProgress(ExtractProgress(record.index, written, record.uncompressedSize))
            if (actual != record.crc32) return ExtractResult.CrcMismatch(record.crc32, actual)
            return ExtractResult.Success(written, actual, crcChecked = true)
        } finally {
            decoder.close()
        }
    }

    override fun close() = source.close()
}

/** Adds the CRC of the first [length] output bytes to [crc]; a non-null result means the run was cancelled. */
internal fun crcOfOutput(output: ArchiveOutput, length: Long, crc: Crc32, cancel: ArchiveCancel): ExtractResult? {
    val buffer = ByteArray(256 * 1024)
    var position = 0L
    while (position < length) {
        if (cancel.isCancelled()) return ExtractResult.Cancelled
        val want = minOf(buffer.size.toLong(), length - position).toInt()
        val read = output.readAt(position, buffer, 0, want)
        if (read <= 0) throw ArchiveFormatException("Output is shorter than expected")
        crc.update(buffer, 0, read)
        position += read
    }
    return null
}

internal fun ZipEntryRecord.toEntry(): ArchiveEntry = ArchiveEntry(
    index = index,
    path = name,
    isDirectory = isDirectory,
    uncompressedSize = uncompressedSize,
    compressedSize = compressedSize,
    crc32 = crc32,
    isEncrypted = isEncrypted,
    modifiedEpochMs = modifiedEpochMs,
)

package com.nuvio.app.features.archive.zip

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveFormatException

/*
 * Zip structures per PKWARE APPNOTE.TXT 6.3.x: 4.3.7 local file header, 4.3.12 central directory header,
 * 4.3.14 zip64 end of central directory record, 4.3.15 zip64 locator, 4.3.16 end of central directory,
 * 4.5.3 zip64 extended information extra field (id 0x0001), 4.6.9 Info-ZIP Unicode Path (0x7075).
 */

internal const val ZIP_METHOD_STORED = 0
internal const val ZIP_METHOD_DEFLATE = 8

private const val SIG_EOCD = 0x06054b50L
private const val SIG_ZIP64_LOCATOR = 0x07064b50L
private const val SIG_ZIP64_EOCD = 0x06064b50L
private const val SIG_CENTRAL = 0x02014b50L
private const val SIG_LOCAL = 0x04034b50L

/** How much of the end of the file the first read takes: the EOCD (22 B) plus a comment of up to 64 KiB. */
internal const val ZIP_TAIL_BYTES = 70 * 1024

/** A central directory larger than this is refused rather than read into memory. */
private const val MAX_DIRECTORY_BYTES = 64L * 1024 * 1024

internal data class ZipEntryRecord(
    val index: Int,
    val name: String,
    val flags: Int,
    val method: Int,
    val crc32: Long,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val localHeaderOffset: Long,
    val modifiedEpochMs: Long,
) {
    val isDirectory: Boolean get() = name.endsWith("/")
    val isEncrypted: Boolean get() = flags and 1 != 0
}

internal class ZipDirectory(
    val entries: List<ZipEntryRecord>,
    val comment: String,
    /** Offset of the central directory; everything before it is entry data. */
    val directoryOffset: Long,
    val archiveLength: Long,
) {
    companion object {
        /**
         * Reads the directory from [source]. Needs only the tail of the file: one read of
         * [ZIP_TAIL_BYTES], plus a second one when the directory is bigger than what that read held.
         */
        fun read(source: ArchiveByteSource): ZipDirectory {
            val length = source.length
            if (length < 22) throw ArchiveFormatException("Too small to be a zip file")
            val tailSize = minOf(length, ZIP_TAIL_BYTES.toLong()).toInt()
            val tailStart = length - tailSize
            val tail = readFully(source, tailStart, tailSize)

            val eocd = findEocd(tail) ?: throw ArchiveFormatException("No zip end-of-directory record")
            var entryCount = u16(tail, eocd + 10).toLong()
            var directorySize = u32(tail, eocd + 12)
            var directoryOffset = u32(tail, eocd + 16)
            val commentLength = u16(tail, eocd + 20)
            val comment = tail.decodeToString(eocd + 22, eocd + 22 + commentLength)

            val needsZip64 = entryCount == 0xFFFFL || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL
            if (needsZip64 && eocd >= 20 && u32(tail, eocd - 20) == SIG_ZIP64_LOCATOR) {
                val recordOffset = u64(tail, eocd - 20 + 8)
                val record = fetch(source, tail, tailStart, recordOffset, 56)
                if (u32(record, 0) != SIG_ZIP64_EOCD) throw ArchiveFormatException("Bad zip64 end-of-directory record")
                entryCount = u64(record, 32)
                directorySize = u64(record, 40)
                directoryOffset = u64(record, 48)
            } else if (needsZip64) {
                throw ArchiveFormatException("Zip64 locator missing")
            }
            if (directorySize > MAX_DIRECTORY_BYTES || directorySize < 0L) {
                throw ArchiveFormatException("Central directory too large")
            }
            if (directoryOffset < 0L || directoryOffset + directorySize > length) {
                throw ArchiveFormatException("Central directory lies outside the file")
            }
            val directory = fetch(source, tail, tailStart, directoryOffset, directorySize.toInt())
            return ZipDirectory(parseEntries(directory, entryCount), comment, directoryOffset, length)
        }

        /** Parses the central directory records in [directory]. */
        internal fun parseEntries(directory: ByteArray, expectedCount: Long): List<ZipEntryRecord> {
            val entries = ArrayList<ZipEntryRecord>()
            var pos = 0
            while (pos + 46 <= directory.size && (expectedCount < 0 || entries.size < expectedCount)) {
                if (u32(directory, pos) != SIG_CENTRAL) throw ArchiveFormatException("Bad central directory entry at $pos")
                val flags = u16(directory, pos + 8)
                val method = u16(directory, pos + 10)
                val dosTime = u16(directory, pos + 12)
                val dosDate = u16(directory, pos + 14)
                val crc = u32(directory, pos + 16)
                var compressed = u32(directory, pos + 20)
                var uncompressed = u32(directory, pos + 24)
                val nameLength = u16(directory, pos + 28)
                val extraLength = u16(directory, pos + 30)
                val commentLength = u16(directory, pos + 32)
                var localOffset = u32(directory, pos + 42)
                val next = pos + 46 + nameLength + extraLength + commentLength
                if (next > directory.size) throw ArchiveFormatException("Truncated central directory")
                var name = directory.decodeToString(pos + 46, pos + 46 + nameLength)
                var extra = pos + 46 + nameLength
                val extraEnd = extra + extraLength
                while (extra + 4 <= extraEnd) {
                    val id = u16(directory, extra)
                    val size = u16(directory, extra + 2)
                    val body = extra + 4
                    if (body + size > extraEnd) break
                    if (id == 0x0001) {
                        // Only the fields whose 32-bit value is saturated are present, in this order (APPNOTE 4.5.3).
                        var at = body
                        if (uncompressed == 0xFFFFFFFFL && at + 8 <= body + size) { uncompressed = u64(directory, at); at += 8 }
                        if (compressed == 0xFFFFFFFFL && at + 8 <= body + size) { compressed = u64(directory, at); at += 8 }
                        if (localOffset == 0xFFFFFFFFL && at + 8 <= body + size) { localOffset = u64(directory, at) }
                    } else if (id == 0x7075 && size >= 5 && directory[body].toInt() == 1) {
                        name = directory.decodeToString(body + 5, body + size)
                    }
                    extra = body + size
                }
                entries += ZipEntryRecord(
                    index = entries.size,
                    name = name.replace('\\', '/').trimStart('/'),
                    flags = flags,
                    method = method,
                    crc32 = crc,
                    compressedSize = compressed,
                    uncompressedSize = uncompressed,
                    localHeaderOffset = localOffset,
                    modifiedEpochMs = dosToEpochMs(dosDate, dosTime),
                )
                pos = next
            }
            return entries
        }

        private fun findEocd(tail: ByteArray): Int? {
            var pos = tail.size - 22
            val lowest = maxOf(0, tail.size - 22 - 0xFFFF)
            while (pos >= lowest) {
                if (u32(tail, pos) == SIG_EOCD && pos + 22 + u16(tail, pos + 20) <= tail.size) return pos
                pos--
            }
            return null
        }

        /** Bytes `[offset, offset+size)` of the file, taken from [tail] when they are inside it. */
        private fun fetch(source: ArchiveByteSource, tail: ByteArray, tailStart: Long, offset: Long, size: Int): ByteArray {
            if (offset >= tailStart && offset + size <= tailStart + tail.size) {
                return tail.copyOfRange((offset - tailStart).toInt(), (offset - tailStart).toInt() + size)
            }
            return readFully(source, offset, size)
        }
    }
}

/** Where an entry's data starts, read from its local header (which may carry different extra data than the directory). */
internal fun locateEntryData(source: ArchiveByteSource, entry: ZipEntryRecord): Long {
    val header = readFully(source, entry.localHeaderOffset, 30)
    if (u32(header, 0) != SIG_LOCAL) throw ArchiveFormatException("Bad local header for ${entry.name}")
    return entry.localHeaderOffset + 30 + u16(header, 26) + u16(header, 28)
}

internal fun readFully(source: ArchiveByteSource, offset: Long, size: Int): ByteArray {
    val buffer = ByteArray(size)
    var read = 0
    while (read < size) {
        val n = source.readAt(offset + read, buffer, read, size - read)
        if (n <= 0) throw ArchiveFormatException("Unexpected end of file at ${offset + read}")
        read += n
    }
    return buffer
}

internal fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

internal fun u32(b: ByteArray, o: Int): Long =
    (u16(b, o).toLong()) or (u16(b, o + 2).toLong() shl 16)

internal fun u64(b: ByteArray, o: Int): Long = u32(b, o) or (u32(b, o + 4) shl 32)

/** MS-DOS date and time (local time, no zone known) as milliseconds, treating them as UTC. */
private fun dosToEpochMs(date: Int, time: Int): Long {
    val year = 1980 + (date shr 9)
    val month = ((date shr 5) and 0xF).coerceIn(1, 12)
    val day = (date and 0x1F).coerceIn(1, 31)
    val hour = (time shr 11).coerceIn(0, 23)
    val minute = ((time shr 5) and 0x3F).coerceIn(0, 59)
    val second = ((time and 0x1F) * 2).coerceIn(0, 59)
    // Days from civil (Howard Hinnant's algorithm).
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146097L + doe - 719468L
    return ((days * 24 + hour) * 60 + minute) * 60_000L + second * 1000L
}

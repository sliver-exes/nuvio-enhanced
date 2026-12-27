package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveEntry

/**
 * RAR4 and RAR5 files stored without compression (method 0, `-m0`, the usual scene release) lie as raw bytes
 * inside their file blocks, so a video is a list of (part, offset, length) spans: one per volume it crosses.
 * This reads block headers only. rar2fs does the same for its stream-through ("store only" files are
 * served from the volume files at the offsets found in the headers; github.com/hasse69/rar2fs).
 *
 * Formats: RAR5 per rarlab.com/technote.htm (block header = CRC32, vint size, vint type, vint flags, extra area
 * size, data size; file header fields; "Data area is continuing from previous volume" 0x0008 and "continuing in
 * next volume" 0x0010). RAR4 per libarchive's reader (archive_read_support_format_rar.c: HEAD_SIZE, ADD_SIZE
 * 0x8000, FHD_SPLIT_BEFORE 0x0001, FHD_SPLIT_AFTER 0x0002, MHD_PASSWORD 0x0080).
 * Compressed, encrypted and header-encrypted archives answer [StreamMapResult.NotStreamable].
 */
internal class RarStreamMapper(
    /** Names of parts known to be absent right after the given ones (from a folder listing); the successor name is used otherwise. */
    private val missingNames: List<String> = emptyList(),
) : StreamMapper {
    private class Fragment(val partIndex: Int, val offset: Long, val length: Long)

    private class RarFile(
        val name: String,
        val unpackedSize: Long,
        val stored: Boolean,
        val encrypted: Boolean,
        val solid: Boolean,
        var crc32: Long?,
        val fragments: MutableList<Fragment> = ArrayList(),
        var continuesInNextPart: Boolean = false,
    )

    private class PartScan(val files: List<ScannedFile>, val volumeContinues: Boolean)

    private class ScannedFile(
        val name: String,
        val unpackedSize: Long,
        val stored: Boolean,
        val encrypted: Boolean,
        val solid: Boolean,
        val crc32: Long?,
        val dataOffset: Long,
        val packSize: Long,
        val splitBefore: Boolean,
        val splitAfter: Boolean,
    )

    override fun map(parts: List<MapPart>): ArchiveMapping = guardedMapping {
        if (parts.isEmpty()) fail(NotStreamableReason.Corrupt, "No parts")
        val head = parts[0].source.readFully(0, minOf(8L, parts[0].size).toInt())
        val v5 = head.size >= 8 && head.contentEquals(RAR5)
        val v4 = head.size >= 7 && head.copyOf(7).contentEquals(RAR4)
        if (!v5 && !v4) fail(NotStreamableReason.Unsupported, "Not a RAR file (a self-extracting RAR is not read)")

        val files = ArrayList<RarFile>()
        var open: RarFile? = null
        for ((partIndex, part) in parts.withIndex()) {
            val scan = if (v5) scanRar5(part.source, partIndex) else scanRar4(part.source, partIndex)
            for (f in scan.files) {
                if (f.splitBefore) {
                    val current = open
                    if (current == null || current.name != f.name) {
                        // The data continues a file whose start is in a part we do not have.
                        val first = VolumeNaming.parse(parts[0].name)?.let { PartLocator.nameAt(it, 0) } ?: parts[0].name
                        fail(NotStreamableReason.MissingParts, "${f.name} starts in an earlier part", listOf(first))
                    }
                    current.fragments += Fragment(partIndex, f.dataOffset, f.packSize)
                    current.continuesInNextPart = f.splitAfter
                    // RAR4: the header of a volume that continues (split-after) holds the CRC of that volume's data only;
                    // the CRC of the whole file is in the header of the last volume (checked against libarchive's
                    // test_rar_multivolume_uncompressed_files set: the last header's CRC equals crc32 of all fragments).
                    if (v4 && !f.splitAfter) current.crc32 = f.crc32
                    if (!f.splitAfter) open = null
                } else {
                    val file = RarFile(f.name, f.unpackedSize, f.stored, f.encrypted, f.solid, if (v4 && f.splitAfter) null else f.crc32)
                    file.fragments += Fragment(partIndex, f.dataOffset, f.packSize)
                    file.continuesInNextPart = f.splitAfter
                    files += file
                    open = if (f.splitAfter) file else null
                }
            }
        }

        // A file still open after the last part continues in a part that is not there.
        val missingAfter = if (files.lastOrNull()?.continuesInNextPart == true) {
            missingNames.ifEmpty { listOfNotNull(VolumeNaming.parse(parts.last().name)?.let(VolumeNaming::successor)) }
        } else {
            emptyList()
        }

        val entries = files.mapIndexed { index, file ->
            val entry = ArchiveEntry(index, file.name, false, file.unpackedSize, file.fragments.sumOf { it.length }, file.crc32, file.encrypted)
            MappedEntry(entry, resultFor(file, missingAfter))
        }
        ArchiveMapping.Entries(entries)
    }

    private fun resultFor(file: RarFile, missingAfter: List<String>): StreamMapResult {
        if (file.encrypted) return StreamMapResult.NotStreamable(NotStreamableReason.Encrypted, "${file.name} is encrypted")
        if (!file.stored) {
            return StreamMapResult.NotStreamable(
                if (file.solid) NotStreamableReason.Solid else NotStreamableReason.Compressed,
                "${file.name} is compressed",
            )
        }
        if (file.continuesInNextPart) {
            return StreamMapResult.NotStreamable(NotStreamableReason.MissingParts, "${file.name} continues in a part that is not there", missingAfter)
        }
        val packed = file.fragments.sumOf { it.length }
        if (packed != file.unpackedSize) {
            return StreamMapResult.NotStreamable(NotStreamableReason.Corrupt, "${file.name}: stored size $packed differs from ${file.unpackedSize}")
        }
        val crc = if (file.fragments.size == 1) file.crc32 else null
        return StreamMapResult.Mapped(
            VirtualFileMap(
                name = file.name.substringAfterLast('/'),
                size = file.unpackedSize,
                segments = file.fragments.map { StreamSegment(it.partIndex, it.offset, it.length) },
                crc32 = crc,
            ),
        )
    }

    // ---- RAR5 ----

    private fun scanRar5(source: ArchiveByteSource, partIndex: Int): PartScan {
        val files = ArrayList<ScannedFile>()
        var position = 8L
        var volumeContinues = false
        while (position + 7 <= source.length) {
            val lead = source.readFully(position, minOf(11L, source.length - position).toInt())
            // CRC32 (4), then the header size vint.
            val sizeReader = Vint(lead, 4)
            val headerSize = sizeReader.read()
            val bodyStart = position + sizeReader.position
            val body = source.readFully(bodyStart, headerSize.toInt().also { if (headerSize > 2_100_000) fail(NotStreamableReason.Corrupt, "RAR5 header of $headerSize bytes") })
            val r = Vint(body, 0)
            val type = r.read().toInt()
            val flags = r.read()
            val extraSize = if (flags and 0x1L != 0L) r.read() else 0L
            val dataSize = if (flags and 0x2L != 0L) r.read() else 0L
            val next = bodyStart + headerSize + dataSize
            when (type) {
                4 -> fail(NotStreamableReason.Encrypted, "The archive headers are encrypted", headersEncrypted = true)
                1 -> Unit // main header: archive flags (volume, solid) are per file below
                5 -> {
                    val endFlags = r.read()
                    volumeContinues = endFlags and 0x1L != 0L
                }
                2 -> {
                    val fileFlags = r.read()
                    val unpacked = r.read()
                    r.read() // attributes
                    if (fileFlags and 0x2L != 0L) r.skip(4) // mtime
                    val crc = if (fileFlags and 0x4L != 0L) body.u32(r.position).also { r.skip(4) } else null
                    val compression = r.read()
                    r.read() // host OS
                    val nameLength = r.read().toInt()
                    val name = body.decodeToString(r.position, r.position + nameLength)
                    val isDirectory = fileFlags and 0x1L != 0L
                    val method = ((compression shr 7) and 0x7).toInt()
                    val solid = compression and 0x40L != 0L
                    val encrypted = hasEncryptionRecord(body, body.size - extraSize.toInt(), body.size)
                    if (!isDirectory) {
                        files += ScannedFile(
                            name = name, unpackedSize = unpacked, stored = method == 0, encrypted = encrypted, solid = solid,
                            crc32 = crc, dataOffset = bodyStart + headerSize, packSize = dataSize,
                            splitBefore = flags and 0x8L != 0L, splitAfter = flags and 0x10L != 0L,
                        )
                    }
                }
                else -> Unit
            }
            position = next
            if (type == 5) break
        }
        return PartScan(files, volumeContinues)
    }

    /** The extra area is a list of (size vint, type vint, data); type 1 is the file encryption record. */
    private fun hasEncryptionRecord(body: ByteArray, from: Int, to: Int): Boolean {
        if (from < 0 || from >= to) return false
        var at = from
        while (at < to) {
            val r = Vint(body, at)
            val size = r.read().toInt()
            val recordStart = r.position
            val type = r.read()
            if (type == 1L) return true
            if (size <= 0) return false
            at = recordStart + size
        }
        return false
    }

    private class Vint(private val data: ByteArray, var position: Int) {
        fun read(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (position >= data.size || shift > 63) fail(NotStreamableReason.Corrupt, "Bad RAR5 integer")
                val b = data.u8(position++)
                value = value or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
            }
        }

        fun skip(count: Int) {
            position += count
        }
    }

    // ---- RAR4 ----

    private fun scanRar4(source: ArchiveByteSource, partIndex: Int): PartScan {
        val files = ArrayList<ScannedFile>()
        var position = 7L
        var volumeContinues = false
        var solidArchive = false
        while (position + 7 <= source.length) {
            val base = source.readFully(position, 7)
            val type = base.u8(2)
            val flags = base.u16(3)
            val headSize = base.u16(5)
            if (headSize < 7) fail(NotStreamableReason.Corrupt, "RAR4 header of $headSize bytes at $position")
            val header = source.readFully(position, minOf(headSize.toLong(), source.length - position).toInt())
            var addSize = if (flags and 0x8000 != 0 && header.size >= 11) header.u32(7) else 0L
            when (type) {
                0x73 -> {
                    if (flags and 0x0080 != 0) fail(NotStreamableReason.Encrypted, "The archive headers are encrypted", headersEncrypted = true)
                    solidArchive = flags and 0x0008 != 0
                }
                0x7B -> {
                    volumeContinues = flags and 0x0001 != 0
                    position += headSize + addSize
                    break
                }
                0x74 -> {
                    if (header.size < 32) fail(NotStreamableReason.Corrupt, "Short RAR4 file header at $position")
                    var packSize = header.u32(7)
                    var unpacked = header.u32(11)
                    val crc = header.u32(16)
                    val method = header.u8(25)
                    val nameSize = header.u16(26)
                    var nameAt = 32
                    if (flags and 0x0100 != 0) {
                        if (header.size < 40) fail(NotStreamableReason.Corrupt, "Short RAR4 large file header at $position")
                        packSize = packSize or (header.u32(32) shl 32)
                        unpacked = unpacked or (header.u32(36) shl 32)
                        nameAt = 40
                    }
                    addSize = packSize
                    var nameEnd = nameAt
                    // With the unicode flag (0x0200) the name is "oem\0encoded"; the part before the zero is enough.
                    while (nameEnd < nameAt + nameSize && nameEnd < header.size && header[nameEnd] != 0.toByte()) nameEnd++
                    val name = header.decodeToString(nameAt, nameEnd).replace('\\', '/')
                    val isDirectory = (flags and 0xE0) == 0xE0
                    if (!isDirectory) {
                        files += ScannedFile(
                            name = name, unpackedSize = unpacked, stored = method == 0x30, encrypted = flags and 0x0004 != 0,
                            solid = solidArchive || flags and 0x0010 != 0, crc32 = crc, dataOffset = position + headSize, packSize = packSize,
                            splitBefore = flags and 0x0001 != 0, splitAfter = flags and 0x0002 != 0,
                        )
                    }
                }
                else -> Unit
            }
            position += headSize + addSize
        }
        return PartScan(files, volumeContinues)
    }

    private companion object {
        val RAR5 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        val RAR4 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
    }
}

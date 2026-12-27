package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveEntry

/**
 * Plain tar (not .tar.gz) is stored by nature: every file lies as is after its 512-byte header, so the map is
 * header arithmetic. Reads one header per file. Several parts (`.tar.001`, `.002`) are read as one stream.
 * Format: POSIX ustar (IEEE 1003.1) plus GNU long names ('L') and pax per-file records ('x', `path` and `size`).
 */
internal object TarStreamMapper : StreamMapper {
    private const val BLOCK = 512

    override fun map(parts: List<MapPart>): ArchiveMapping = guardedMapping {
        val concat = ConcatByteSource(parts.map { it.source })
        val sizes = parts.map { it.size }
        val entries = ArrayList<MappedEntry>()
        var position = 0L
        var longName: String? = null
        var paxPath: String? = null
        var paxSize: Long? = null
        var index = 0
        var zeroBlocks = 0
        while (position + BLOCK <= concat.length) {
            val header = concat.readFully(position, BLOCK)
            if (header.all { it == 0.toByte() }) {
                if (++zeroBlocks >= 2) break
                position += BLOCK
                continue
            }
            zeroBlocks = 0
            if (!checksumOk(header)) {
                if (position == 0L) fail(NotStreamableReason.Unsupported, "Not a tar file")
                fail(NotStreamableReason.Corrupt, "Bad tar header checksum at $position")
            }
            val type = header[156].toInt().toChar()
            val declared = parseSize(header)
            val dataStart = position + BLOCK
            val next = dataStart + (declared + BLOCK - 1) / BLOCK * BLOCK
            when (type) {
                'L' -> longName = readText(concat, dataStart, declared)
                'x' -> {
                    val pax = parsePax(readText(concat, dataStart, declared))
                    paxPath = pax["path"]
                    paxSize = pax["size"]?.toLongOrNull()
                }
                'g', 'K' -> Unit
                '0', '\u0000', '7' -> {
                    val size = paxSize ?: declared
                    val path = (paxPath ?: longName ?: ustarName(header)).trimStart('/')
                    longName = null
                    paxPath = null
                    paxSize = null
                    val entryNext = dataStart + (size + BLOCK - 1) / BLOCK * BLOCK
                    if (dataStart + size > concat.length) {
                        fail(NotStreamableReason.Corrupt, "$path runs past the end of the tar")
                    }
                    val entry = ArchiveEntry(index++, path, false, size, size, null)
                    entries += MappedEntry(
                        entry,
                        StreamMapResult.Mapped(VirtualFileMap(entry.name, size, segmentsOfConcatenation(sizes, dataStart, size))),
                    )
                    position = entryNext
                    continue
                }
                else -> {
                    // Directories, links, devices: no body worth playing. A pax size on them does not apply to the next file.
                    longName = null
                    paxPath = null
                    paxSize = null
                }
            }
            position = next
        }
        ArchiveMapping.Entries(entries)
    }

    private fun checksumOk(header: ByteArray): Boolean {
        var sum = 0L
        for (i in 0 until BLOCK) sum += if (i in 148..155) 0x20 else header.u8(i)
        val stored = octal(header, 148, 8) ?: return false
        return stored == sum
    }

    private fun parseSize(header: ByteArray): Long {
        if (header.u8(124) and 0x80 != 0) {
            // GNU base-256: big-endian, the top bit marks it.
            var value = (header.u8(124) and 0x7f).toLong()
            for (i in 125 until 136) value = (value shl 8) or header.u8(i).toLong()
            return value
        }
        return octal(header, 124, 12) ?: fail(NotStreamableReason.Corrupt, "Bad tar size field")
    }

    private fun octal(buffer: ByteArray, at: Int, length: Int): Long? {
        var end = at + length
        while (end > at && (buffer[end - 1] == 0.toByte() || buffer[end - 1] == 0x20.toByte())) end--
        var start = at
        while (start < end && buffer[start] == 0x20.toByte()) start++
        if (start == end) return 0
        var value = 0L
        for (i in start until end) {
            val digit = buffer.u8(i) - '0'.code
            if (digit !in 0..7) return null
            value = value * 8 + digit
        }
        return value
    }

    private fun cString(buffer: ByteArray, at: Int, length: Int): String {
        var end = at
        while (end < at + length && buffer[end] != 0.toByte()) end++
        return buffer.decodeToString(at, end)
    }

    private fun ustarName(header: ByteArray): String {
        val name = cString(header, 0, 100)
        val ustar = header.decodeToString(257, 262) == "ustar"
        val prefix = if (ustar) cString(header, 345, 155) else ""
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun readText(source: com.nuvio.app.features.archive.ArchiveByteSource, at: Long, size: Long): String {
        if (size > 1_000_000) fail(NotStreamableReason.Corrupt, "Tar extended header of $size bytes")
        return source.readFully(at, size.toInt()).decodeToString().trimEnd('\u0000', '\n')
    }

    /** `"<len> key=value\n"` records. */
    private fun parsePax(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (line in text.split('\n')) {
            val body = line.substringAfter(' ', "")
            val key = body.substringBefore('=', "")
            if (key.isNotEmpty()) out[key] = body.substringAfter('=')
        }
        return out
    }
}

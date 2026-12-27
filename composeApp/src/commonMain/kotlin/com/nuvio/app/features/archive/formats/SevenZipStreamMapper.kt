package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveEntry

/**
 * 7z files in a folder that uses only the Copy coder (`7z a -mx0`) are raw bytes at known offsets. Reads the
 * 32-byte signature header and the header database (decoding it first when it is LZMA-compressed, which 7-Zip
 * does by default even at -mx0: ip7z/7zip CPP/7zip/Archive/7z/7zHandlerOut.cpp:859 `_compressHeaders = true`).
 * Structure per ip7z/7zip DOC/7zFormat.txt. Any other coder, an AES coder or encrypted headers: not streamable.
 * Several parts (`.7z.001`) are read as one stream.
 */
internal object SevenZipStreamMapper : StreamMapper {
    private val SIGNATURE = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
    private val COPY = byteArrayOf(0x00)
    private val LZMA = byteArrayOf(0x03, 0x01, 0x01)
    private val AES = byteArrayOf(0x06, 0xF1.toByte(), 0x07, 0x01)

    private class Coder(val id: ByteArray, val props: ByteArray, val numIn: Int, val numOut: Int)

    private class Folder(val coders: List<Coder>, val unpackSizes: List<Long>, var crc: Long? = null) {
        val isCopy: Boolean get() = coders.size == 1 && coders[0].id.contentEquals(COPY)
        val isEncrypted: Boolean get() = coders.any { it.id.contentEquals(AES) }
        val mainUnpackSize: Long get() = unpackSizes.last()
        var packStreamCount = 1
    }

    private class StreamsInfo(
        val packPos: Long,
        val packSizes: List<Long>,
        val folders: List<Folder>,
        /** Per folder: sizes of the files in it, in order. */
        val subSizes: List<List<Long>>,
        /** Per folder: CRC of each file in it (null when unknown). */
        val subCrcs: List<List<Long?>>,
    )

    private class Reader(val data: ByteArray, var pos: Int = 0) {
        fun byte(): Int {
            if (pos >= data.size) fail(NotStreamableReason.Corrupt, "7z header ends early")
            return data.u8(pos++)
        }

        fun number(): Long {
            val first = byte()
            var mask = 0x80
            var value = 0L
            for (i in 0 until 8) {
                if (first and mask == 0) {
                    val high = (first and (mask - 1)).toLong()
                    return value or (high shl (8 * i))
                }
                value = value or (byte().toLong() shl (8 * i))
                mask = mask shr 1
            }
            return value
        }

        fun int(): Int = number().let { if (it > Int.MAX_VALUE) fail(NotStreamableReason.Corrupt, "7z count $it too large") else it.toInt() }

        fun u32(): Long = data.u32(pos).also { pos += 4 }

        fun bytes(count: Int): ByteArray {
            if (count < 0 || pos + count > data.size) fail(NotStreamableReason.Corrupt, "7z header ends early")
            return data.copyOfRange(pos, pos + count).also { pos += count }
        }

        fun bits(count: Int): BooleanArray {
            val out = BooleanArray(count)
            var current = 0
            var mask = 0
            for (i in 0 until count) {
                if (mask == 0) {
                    current = byte()
                    mask = 0x80
                }
                out[i] = current and mask != 0
                mask = mask shr 1
            }
            return out
        }

        /** `AllAreDefined` byte, then a bit vector when it is zero. */
        fun definedVector(count: Int): BooleanArray {
            val all = byte()
            return if (all != 0) BooleanArray(count) { true } else bits(count)
        }
    }

    override fun map(parts: List<MapPart>): ArchiveMapping = guardedMapping {
        val concat = ConcatByteSource(parts.map { it.source })
        val sizes = parts.map { it.size }
        val start = concat.readFully(0, 32)
        if (!start.copyOf(6).contentEquals(SIGNATURE)) fail(NotStreamableReason.Unsupported, "Not a 7z file")
        val nextOffset = start.u64(12)
        val nextSize = start.u64(20)
        if (nextSize == 0L) return@guardedMapping ArchiveMapping.Entries(emptyList())
        if (nextSize > 64L * 1024 * 1024 || 32 + nextOffset + nextSize > concat.length) {
            fail(NotStreamableReason.MissingParts, "The 7z header lies past the end of the data (a part is missing?)")
        }
        var header = concat.readFully(32 + nextOffset, nextSize.toInt())
        // An encoded header holds the real one, compressed (and possibly again).
        var depth = 0
        while (header.isNotEmpty() && header[0].toInt() == 0x17) {
            if (++depth > 3) fail(NotStreamableReason.Corrupt, "7z header is wrapped too deeply")
            val r = Reader(header, 1)
            val info = readStreamsInfo(r)
            val folder = info.folders.firstOrNull() ?: fail(NotStreamableReason.Corrupt, "Encoded 7z header has no folder")
            if (folder.isEncrypted) fail(NotStreamableReason.Encrypted, "The 7z headers are encrypted", headersEncrypted = true)
            val packed = concat.readFully(32 + info.packPos, info.packSizes.first().toInt())
            header = when {
                folder.coders.size == 1 && folder.coders[0].id.contentEquals(LZMA) ->
                    LzmaDecoder(folder.coders[0].props).decode(packed, folder.mainUnpackSize.toInt())
                folder.isCopy -> packed
                else -> fail(NotStreamableReason.Unsupported, "7z header uses a coder this reader does not decode")
            }
        }
        if (header.isEmpty() || header[0].toInt() != 0x01) fail(NotStreamableReason.Corrupt, "7z header does not start with kHeader")
        parseHeader(Reader(header, 1), sizes)
    }

    private fun parseHeader(r: Reader, partSizes: List<Long>): ArchiveMapping {
        var streams: StreamsInfo? = null
        var names: List<String> = emptyList()
        var emptyStream: BooleanArray? = null
        var emptyFile: BooleanArray? = null
        var numFiles = 0
        while (true) {
            when (val id = r.byte()) {
                0x00 -> break
                0x02 -> skipProperties(r)
                0x03 -> fail(NotStreamableReason.Unsupported, "7z additional streams are not read")
                0x04 -> streams = readStreamsInfo(r)
                0x05 -> {
                    numFiles = r.int()
                    while (true) {
                        val type = r.byte()
                        if (type == 0) break
                        val size = r.number().toInt()
                        val end = r.pos + size
                        when (type) {
                            0x0E -> emptyStream = r.bits(numFiles)
                            0x0F -> emptyFile = r.bits(emptyStream?.count { it } ?: 0)
                            0x11 -> {
                                if (r.byte() != 0) fail(NotStreamableReason.Unsupported, "External 7z names")
                                names = readNames(r, end, numFiles)
                            }
                        }
                        r.pos = end
                    }
                }
                else -> fail(NotStreamableReason.Corrupt, "Unexpected 7z header property $id")
            }
        }
        val info = streams
        val entries = ArrayList<MappedEntry>()
        // Files with a stream take the folders' sub-streams in order; empty-stream entries are directories or empty files.
        val streamOwners = ArrayList<Pair<Int, Int>>() // (folder, substream)
        info?.subSizes?.forEachIndexed { folder, list -> list.indices.forEach { streamOwners += folder to it } }
        var streamIndex = 0
        var emptyIndex = 0
        val folderStart = ArrayList<Long>()
        if (info != null) {
            var packOffset = 32 + info.packPos
            var packStream = 0
            for (folder in info.folders) {
                folderStart += packOffset
                repeat(folder.packStreamCount) { packOffset += info.packSizes[packStream++] }
            }
        }
        for (i in 0 until numFiles) {
            val name = names.getOrElse(i) { "file$i" }.replace('\\', '/')
            val isEmpty = emptyStream?.getOrNull(i) == true
            if (isEmpty) {
                val isFile = emptyFile?.getOrNull(emptyIndex) == true
                emptyIndex++
                if (isFile) entries += MappedEntry(ArchiveEntry(entries.size, name, false, 0, 0, null), StreamMapResult.NotStreamable(NotStreamableReason.Corrupt, "Empty file"))
                continue
            }
            if (info == null || streamIndex >= streamOwners.size) fail(NotStreamableReason.Corrupt, "7z file $name has no data stream")
            val (folderIndex, sub) = streamOwners[streamIndex++]
            val folder = info.folders[folderIndex]
            val size = info.subSizes[folderIndex][sub]
            val crc = info.subCrcs[folderIndex][sub]
            val entry = ArchiveEntry(entries.size, name, false, size, size, crc, folder.isEncrypted)
            val result: StreamMapResult = when {
                folder.isEncrypted -> StreamMapResult.NotStreamable(NotStreamableReason.Encrypted, "$name is encrypted")
                !folder.isCopy -> StreamMapResult.NotStreamable(
                    if (info.subSizes[folderIndex].size > 1) NotStreamableReason.Solid else NotStreamableReason.Compressed,
                    "$name is compressed",
                )
                else -> {
                    val within = info.subSizes[folderIndex].take(sub).sum()
                    StreamMapResult.Mapped(
                        VirtualFileMap(name.substringAfterLast('/'), size, segmentsOfConcatenation(partSizes, folderStart[folderIndex] + within, size), crc),
                    )
                }
            }
            entries += MappedEntry(entry, result)
        }
        return ArchiveMapping.Entries(entries)
    }

    private fun readNames(r: Reader, end: Int, count: Int): List<String> {
        val names = ArrayList<String>(count)
        val sb = StringBuilder()
        while (names.size < count && r.pos + 2 <= end) {
            val unit = r.data.u16(r.pos)
            r.pos += 2
            if (unit == 0) {
                names += sb.toString()
                sb.setLength(0)
            } else {
                sb.append(unit.toChar())
            }
        }
        return names
    }

    private fun skipProperties(r: Reader) {
        while (true) {
            if (r.byte() == 0) return
            r.pos += r.number().toInt()
        }
    }

    private fun readDigests(r: Reader, count: Int): List<Long?> {
        val defined = r.definedVector(count)
        return defined.map { if (it) r.u32() else null }
    }

    private fun readStreamsInfo(r: Reader): StreamsInfo {
        var packPos = 0L
        var packSizes: List<Long> = emptyList()
        var folders: List<Folder> = emptyList()
        var subSizes: List<List<Long>>? = null
        var subCrcs: List<List<Long?>>? = null
        while (true) {
            when (val id = r.byte()) {
                0x00 -> break
                0x06 -> {
                    packPos = r.number()
                    val n = r.int()
                    val sizes = ArrayList<Long>()
                    while (true) {
                        when (r.byte()) {
                            0x00 -> break
                            0x09 -> repeat(n) { sizes += r.number() }
                            0x0A -> readDigests(r, n)
                            else -> fail(NotStreamableReason.Corrupt, "Bad 7z pack info")
                        }
                    }
                    packSizes = sizes
                }
                0x07 -> folders = readUnpackInfo(r)
                0x08 -> {
                    val result = readSubStreams(r, folders)
                    subSizes = result.first
                    subCrcs = result.second
                }
                else -> fail(NotStreamableReason.Corrupt, "Unexpected 7z streams property $id")
            }
        }
        // Without SubStreamsInfo every folder holds one file of the folder's size.
        val sizes = subSizes ?: folders.map { listOf(it.mainUnpackSize) }
        val crcs = subCrcs ?: folders.map { listOf(it.crc) }
        return StreamsInfo(packPos, packSizes, folders, sizes, crcs)
    }

    private fun readUnpackInfo(r: Reader): List<Folder> {
        if (r.byte() != 0x0B) fail(NotStreamableReason.Corrupt, "7z unpack info without kFolder")
        val count = r.int()
        if (r.byte() != 0) fail(NotStreamableReason.Unsupported, "External 7z folders")
        val shapes = ArrayList<List<Coder>>()
        val packCounts = ArrayList<Int>()
        repeat(count) {
            val numCoders = r.int()
            val coders = ArrayList<Coder>()
            var totalIn = 0
            var totalOut = 0
            repeat(numCoders) {
                val flags = r.byte()
                val id = r.bytes(flags and 0x0F)
                var numIn = 1
                var numOut = 1
                if (flags and 0x10 != 0) {
                    numIn = r.int()
                    numOut = r.int()
                }
                val props = if (flags and 0x20 != 0) r.bytes(r.int()) else ByteArray(0)
                if (flags and 0x80 != 0) fail(NotStreamableReason.Unsupported, "7z alternative methods")
                coders += Coder(id, props, numIn, numOut)
                totalIn += numIn
                totalOut += numOut
            }
            val bindPairs = totalOut - 1
            repeat(bindPairs) {
                r.number()
                r.number()
            }
            val packed = totalIn - bindPairs
            if (packed > 1) repeat(packed) { r.number() }
            shapes += coders
            packCounts += packed
        }
        if (r.byte() != 0x0C) fail(NotStreamableReason.Corrupt, "7z unpack info without kCodersUnpackSize")
        val folders = shapes.mapIndexed { i, coders ->
            val outs = coders.sumOf { it.numOut }
            Folder(coders, List(outs) { r.number() }).also { it.packStreamCount = packCounts[i] }
        }
        while (true) {
            when (r.byte()) {
                0x00 -> break
                0x0A -> readDigests(r, count).forEachIndexed { i, crc -> folders[i].crc = crc }
                else -> fail(NotStreamableReason.Corrupt, "Bad 7z unpack info")
            }
        }
        return folders
    }

    private fun readSubStreams(r: Reader, folders: List<Folder>): Pair<List<List<Long>>, List<List<Long?>>> {
        var counts = folders.map { 1 }
        var id = r.byte()
        if (id == 0x0D) {
            counts = folders.map { r.int() }
            id = r.byte()
        }
        val sizes = ArrayList<List<Long>>()
        for ((i, folder) in folders.withIndex()) {
            val n = counts[i]
            if (n == 0) {
                sizes.add(emptyList())
                continue
            }
            val list = ArrayList<Long>()
            if (id == 0x09) {
                var sum = 0L
                repeat(n - 1) { r.number().also { size -> list += size; sum += size } }
                list += folder.mainUnpackSize - sum
            } else if (n == 1) {
                list += folder.mainUnpackSize
            } else {
                fail(NotStreamableReason.Corrupt, "7z sub-stream sizes are missing")
            }
            sizes.add(list)
        }
        if (id == 0x09) id = r.byte()
        // CRCs are listed only for streams whose folder CRC does not already give them.
        val known = folders.mapIndexed { i, f -> counts[i] == 1 && f.crc != null }
        val unknownCount = counts.indices.sumOf { if (known[it]) 0 else counts[it] }
        val crcs = ArrayList<List<Long?>>()
        var listed: List<Long?> = emptyList()
        while (id != 0x00) {
            if (id == 0x0A) listed = readDigests(r, unknownCount) else fail(NotStreamableReason.Corrupt, "Bad 7z sub-streams property $id")
            id = r.byte()
        }
        var cursor = 0
        for ((i, folder) in folders.withIndex()) {
            crcs.add(if (known[i]) listOf(folder.crc) else List(counts[i]) { listed.getOrNull(cursor++) })
        }
        return sizes to crcs
    }
}

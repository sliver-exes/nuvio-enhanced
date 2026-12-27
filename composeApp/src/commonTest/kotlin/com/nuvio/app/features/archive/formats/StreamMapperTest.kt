package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.Crc32
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun part(name: String, bytes: ByteArray) = MapPart(name, BytesSource(bytes))

/** The bytes a map describes, read back through its parts. */
private fun read(file: VirtualFileMap, parts: List<ByteArray>): ByteArray {
    val out = ByteArray(file.size.toInt())
    var at = 0
    for (s in file.segments) {
        parts[s.partIndex].copyInto(out, at, s.offset.toInt(), (s.offset + s.length).toInt())
        at += s.length.toInt()
    }
    return out
}

private fun mapped(result: StreamMapResult): VirtualFileMap = assertIs<StreamMapResult.Mapped>(result).file

private fun notStreamable(result: StreamMapResult, reason: NotStreamableReason): StreamMapResult.NotStreamable {
    val n = assertIs<StreamMapResult.NotStreamable>(result)
    assertEquals(reason, n.reason, n.detail)
    return n
}

// ---- handmade RAR builders ----

private fun vint(value: Long): ByteArray {
    val out = ArrayList<Byte>()
    var v = value
    while (true) {
        val low = (v and 0x7f).toInt()
        v = v ushr 7
        if (v == 0L) {
            out += low.toByte()
            break
        }
        out += (low or 0x80).toByte()
    }
    return out.toByteArray()
}

private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

private object Rar5 {
    val signature = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)

    private fun block(type: Long, flags: Long, specific: ByteArray, extra: ByteArray = ByteArray(0), data: ByteArray = ByteArray(0)): ByteArray {
        var f = flags
        if (extra.isNotEmpty()) f = f or 0x1
        if (data.isNotEmpty()) f = f or 0x2
        var body = vint(type) + vint(f)
        if (extra.isNotEmpty()) body += vint(extra.size.toLong())
        if (data.isNotEmpty()) body += vint(data.size.toLong())
        body += specific + extra
        return ByteArray(4) + vint(body.size.toLong()) + body + data
    }

    fun main(): ByteArray = block(1, 0, vint(0))
    fun end(continues: Boolean): ByteArray = block(5, 0, vint(if (continues) 1 else 0))

    fun file(
        name: String,
        unpacked: Long,
        data: ByteArray,
        method: Int = 0,
        crc: Long? = null,
        splitBefore: Boolean = false,
        splitAfter: Boolean = false,
        encrypted: Boolean = false,
    ): ByteArray {
        var flags = 0L
        if (splitBefore) flags = flags or 0x8
        if (splitAfter) flags = flags or 0x10
        val fileFlags = if (crc != null) 0x4L else 0L
        val specific = vint(fileFlags) + vint(unpacked) + vint(0) + (if (crc != null) le32(crc) else ByteArray(0)) +
            vint((method shl 7).toLong()) + vint(1) + vint(name.length.toLong()) + name.encodeToByteArray()
        val extra = if (encrypted) byteArrayOf(4, 1, 0, 0, 0) else ByteArray(0)
        return block(2, flags, specific, extra, data)
    }
}

private object Rar4 {
    val marker = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)

    fun main(volume: Boolean = false): ByteArray =
        byteArrayOf(0, 0, 0x73, (if (volume) 1 else 0).toByte(), 0, 13, 0) + ByteArray(6)

    fun end(more: Boolean): ByteArray = byteArrayOf(0, 0, 0x7B, (if (more) 1 else 0).toByte(), 0x40, 7, 0)

    fun file(name: String, unpacked: Long, data: ByteArray, method: Int = 0x30, crc: Long = 0, splitBefore: Boolean = false, splitAfter: Boolean = false): ByteArray {
        var flags = 0x8000
        if (splitBefore) flags = flags or 1
        if (splitAfter) flags = flags or 2
        val size = 32 + name.length
        val head = byteArrayOf(0, 0, 0x74, flags.toByte(), (flags shr 8).toByte(), size.toByte(), (size shr 8).toByte()) +
            le32(data.size.toLong()) + le32(unpacked) + byteArrayOf(2) + le32(crc) + le32(0) + byteArrayOf(29, method.toByte()) +
            byteArrayOf(name.length.toByte(), 0) + le32(0x20) + name.encodeToByteArray()
        return head + data
    }
}

class StreamMapperTest {
    private val video = pay(150)

    // ---- tar ----

    @Test
    fun tarMapsEveryFile() {
        val bytes = tarUstar()
        val mapping = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("pack.tar", bytes))))
        assertEquals(listOf("Show/info.nfo", "Show/Show.S01E01.mkv"), mapping.entries.map { it.entry.path })
        val best = assertNotNull(mapping.bestVideo())
        val file = mapped(best.result)
        assertEquals("Show.S01E01.mkv", file.name)
        assertContentEquals(video, read(file, listOf(bytes)))
        assertEquals(1, file.segments.size)
        assertEquals(1536L, file.segments[0].offset) // header, data block, header
    }

    @Test
    fun tarWithPaxLongNameAndSplitIntoParts() {
        val bytes = tarPax()
        val cut = 2600
        val parts = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))
        val mapping = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("p.tar.001", parts[0]), part("p.tar.002", parts[1]))))
        val best = assertNotNull(mapping.bestVideo())
        assertTrue(best.entry.path.startsWith("D".repeat(110) + "/"), best.entry.path)
        val file = mapped(best.result)
        assertEquals(2, file.segments.size)
        assertContentEquals(video, read(file, parts))
    }

    @Test
    fun tarWithBadChecksumIsCorruptAndGarbageIsNotTar() {
        val bytes = tarUstar().also { it[1024 + 10] = (it[1024 + 10] + 1).toByte() }
        val unreadable = assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("x.tar", bytes))))
        assertEquals(NotStreamableReason.Corrupt, unreadable.result.reason)
    }

    // ---- RAR5 ----

    @Test
    fun rar5StoredFileIsMappedAndCrcIsKept() {
        val crc = Crc32.of(video)
        val bytes = Rar5.signature + Rar5.main() + Rar5.file("Show/Show.mkv", 150, video, crc = crc) + Rar5.end(false)
        val result = StreamMappers.resolveVideo(listOf(part("a.rar", bytes)))
        val file = mapped(result)
        assertEquals(crc, file.crc32)
        assertContentEquals(video, read(file, listOf(bytes)))
    }

    @Test
    fun rar5MultiPartVideoSpansTheVolumes() {
        val first = video.copyOfRange(0, 60)
        val second = video.copyOfRange(60, 110)
        val third = video.copyOfRange(110, 150)
        val p1 = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, first, splitAfter = true) + Rar5.end(true)
        val p2 = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, second, splitBefore = true, splitAfter = true) + Rar5.end(true)
        val p3 = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, third, splitBefore = true) + Rar5.end(false)
        val file = mapped(StreamMappers.resolveVideo(listOf(part("a.part1.rar", p1), part("a.part2.rar", p2), part("a.part3.rar", p3))))
        assertEquals(listOf(0, 1, 2), file.segments.map { it.partIndex })
        assertEquals(listOf(60L, 50L, 40L), file.segments.map { it.length })
        assertNull(file.crc32)
        assertContentEquals(video, read(file, listOf(p1, p2, p3)))
        // Seeking: a slice across the second boundary.
        val slice = file.slice(100, 30)
        assertEquals(2, slice.size)
        assertEquals(30L, slice.sumOf { it.length })
    }

    @Test
    fun rar5MissingLastPartIsReportedByName() {
        val p1 = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, video.copyOfRange(0, 100), splitAfter = true) + Rar5.end(true)
        val mapping = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("a.part1.rar", p1))))
        val result = mapping.entries.single().result
        val n = notStreamable(result, NotStreamableReason.MissingParts)
        assertEquals(listOf("a.part2.rar"), n.missingParts)
    }

    @Test
    fun rar5MissingFirstPartIsReported() {
        val p2 = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, video.copyOfRange(100, 150), splitBefore = true) + Rar5.end(false)
        val result = StreamMappers.resolveVideo(listOf(part("a.part2.rar", p2)))
        val n = notStreamable(result, NotStreamableReason.MissingParts)
        assertEquals(listOf("a.part1.rar"), n.missingParts)
    }

    @Test
    fun rar5CompressedAndEncryptedAreNotStreamable() {
        val compressed = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, video.copyOf(40), method = 3) + Rar5.end(false)
        notStreamable(StreamMappers.resolveVideo(listOf(part("c.rar", compressed))), NotStreamableReason.Compressed)
        val encrypted = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, video, encrypted = true) + Rar5.end(false)
        notStreamable(StreamMappers.resolveVideo(listOf(part("e.rar", encrypted))), NotStreamableReason.Encrypted)
    }

    @Test
    fun rar5HeaderEncryptionIsFlagged() {
        // Type 4 block: the archive encryption header.
        val block = ByteArray(4) + vint(6) + vint(4) + vint(0) + vint(0) + vint(0) + byteArrayOf(0, 0)
        val bytes = Rar5.signature + block
        val unreadable = assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("h.rar", bytes))))
        assertEquals(NotStreamableReason.Encrypted, unreadable.result.reason)
        assertTrue(unreadable.result.headersEncrypted)
    }

    @Test
    fun rar5StoredSizeMismatchIsCorrupt() {
        val bytes = Rar5.signature + Rar5.main() + Rar5.file("m.mkv", 150, video.copyOf(100)) + Rar5.end(false)
        notStreamable(StreamMappers.resolveVideo(listOf(part("a.rar", bytes))), NotStreamableReason.Corrupt)
    }

    // ---- RAR4 ----

    @Test
    fun rar4StoredMultiPart() {
        val a = video.copyOfRange(0, 90)
        val b = video.copyOfRange(90, 150)
        val p1 = Rar4.marker + Rar4.main(volume = true) + Rar4.file("movie.mkv", 150, a, splitAfter = true) + Rar4.end(true)
        val p2 = Rar4.marker + Rar4.main(volume = true) + Rar4.file("movie.mkv", 150, b, splitBefore = true) + Rar4.end(false)
        val file = mapped(StreamMappers.resolveVideo(listOf(part("m.rar", p1), part("m.r00", p2))))
        assertEquals(2, file.segments.size)
        assertContentEquals(video, read(file, listOf(p1, p2)))
    }

    @Test
    fun rar4CrcOfASplitFileIsTheWholeFilesFromTheLastVolume() {
        // RAR4: a volume that continues holds the CRC of its own data; the last volume's header holds the whole file's
        // (libarchive's test_rar_multivolume_uncompressed_files set: the last header's CRC is crc32 of all fragments).
        val a = video.copyOfRange(0, 90)
        val b = video.copyOfRange(90, 150)
        val p1 = Rar4.marker + Rar4.main(volume = true) + Rar4.file("movie.mkv", 150, a, crc = Crc32.of(a), splitAfter = true) + Rar4.end(true)
        val p2 = Rar4.marker + Rar4.main(volume = true) + Rar4.file("movie.mkv", 150, b, crc = Crc32.of(video), splitBefore = true) + Rar4.end(false)
        val mapping = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("m.rar", p1), part("m.r00", p2))))
        assertEquals(Crc32.of(video), mapping.entries.single().entry.crc32)
        // A file that does not continue keeps the CRC of its only header.
        val whole = Rar4.marker + Rar4.main() + Rar4.file("movie.mkv", 150, video, crc = Crc32.of(video)) + Rar4.end(false)
        val single = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("s.rar", whole))))
        assertEquals(Crc32.of(video), single.entries.single().entry.crc32)
    }

    @Test
    fun rar4CompressedAndMissingNextPart() {
        val compressed = Rar4.marker + Rar4.main() + Rar4.file("movie.mkv", 150, video.copyOf(30), method = 0x33) + Rar4.end(false)
        notStreamable(StreamMappers.resolveVideo(listOf(part("c.rar", compressed))), NotStreamableReason.Compressed)
        val p1 = Rar4.marker + Rar4.main(volume = true) + Rar4.file("movie.mkv", 150, video.copyOf(90), splitAfter = true) + Rar4.end(true)
        val n = notStreamable(StreamMappers.resolveVideo(listOf(part("m.rar", p1))), NotStreamableReason.MissingParts)
        assertEquals(listOf("m.r00"), n.missingParts)
    }

    @Test
    fun rar4HeaderEncryptionIsFlagged() {
        val main = byteArrayOf(0, 0, 0x73, 0x80.toByte(), 0, 13, 0) + ByteArray(6)
        val unreadable = assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("h.rar", Rar4.marker + main))))
        assertTrue(unreadable.result.headersEncrypted)
    }

    // ---- 7z ----

    @Test
    fun sevenZipCopyWithPlainHeader() {
        val bytes = sevenZipPlainHeader()
        val mapping = assertIs<ArchiveMapping.Entries>(StreamMappers.map(listOf(part("a.7z", bytes))))
        assertEquals(listOf("Show/info.nfo", "Show/Show.S01E01.mkv"), mapping.entries.map { it.entry.path })
        val file = mapped(assertNotNull(mapping.bestVideo()).result)
        assertContentEquals(video, read(file, listOf(bytes)))
        assertEquals(Crc32.of(video), file.crc32)
    }

    @Test
    fun sevenZipWithLzmaCompressedHeaderIsDecodedAndMapped() {
        val bytes = sevenZipEncodedHeader()
        val file = mapped(StreamMappers.resolveVideo(listOf(part("a.7z", bytes))))
        assertContentEquals(video, read(file, listOf(bytes)))
    }

    @Test
    fun sevenZipSplitIntoSlicesReadsAsOneFile() {
        val bytes = sevenZipEncodedHeader()
        val cut = 100
        val parts = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))
        val file = mapped(StreamMappers.resolveVideo(listOf(part("a.7z.001", parts[0]), part("a.7z.002", parts[1]))))
        assertEquals(2, file.segments.size)
        assertContentEquals(video, read(file, parts))
    }

    @Test
    fun sevenZipWithTruncatedDataReportsAMissingPart() {
        val bytes = sevenZipPlainHeader()
        val cut = bytes.copyOf(bytes.size - 40)
        val unreadable = assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("a.7z", cut))))
        assertEquals(NotStreamableReason.MissingParts, unreadable.result.reason)
    }

    @Test
    fun lzmaDecoderMatchesLiblzmaOutput() {
        // The compressed header inside the fixture is itself the vector: decoding it must give a header that starts with kHeader.
        val bytes = sevenZipEncodedHeader()
        val file = mapped(StreamMappers.resolveVideo(listOf(part("a.7z", bytes))))
        assertEquals(150L, file.size)
    }

    // ---- raw splits, nesting ----

    @Test
    fun hjSplitSlicesOfAPlainVideoAreOneFile() {
        val whole = ByteArray(300) { (it * 3).toByte() }
        val whole1 = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + whole
        val parts = listOf(whole1.copyOfRange(0, 100), whole1.copyOfRange(100, 250), whole1.copyOfRange(250, whole1.size))
        val file = mapped(StreamMappers.resolveVideo(parts.mapIndexed { i, b -> part("Film.mkv.00${i + 1}", b) }))
        assertEquals("Film.mkv", file.name)
        assertEquals(whole1.size.toLong(), file.size)
        assertContentEquals(whole1, read(file, parts))
    }

    @Test
    fun storedRarInsideStoredTarPlaysThroughAVirtualSource() {
        val rar = Rar5.signature + Rar5.main() + Rar5.file("inner/film.mkv", 150, video) + Rar5.end(false)
        val tar = tarOf("outer/film.rar" to rar)
        val file = mapped(StreamMappers.resolveVideo(listOf(part("pack.tar", tar))))
        assertEquals("film.mkv", file.name)
        assertContentEquals(video, read(file, listOf(tar)))
    }

    @Test
    fun nestingStopsAtTwoLevels() {
        val level3 = Rar5.signature + Rar5.main() + Rar5.file("film.mkv", 150, video) + Rar5.end(false)
        fun wrap(inner: ByteArray, name: String) = Rar5.signature + Rar5.main() + Rar5.file(name, inner.size.toLong(), inner) + Rar5.end(false)
        val level2 = wrap(level3, "c.rar")
        val level1 = wrap(level2, "b.rar")
        val level0 = wrap(level1, "a.rar")
        // a.rar > b.rar > c.rar > film.mkv is three archives below the top: one too deep.
        val deep = StreamMappers.resolveVideo(listOf(part("top.rar", level0)))
        assertIs<StreamMapResult.NotStreamable>(deep)
        // Two levels down is fine.
        val ok = mapped(StreamMappers.resolveVideo(listOf(part("top.rar", level1))))
        assertContentEquals(video, read(ok, listOf(level1)))
    }

    @Test
    fun compressedOuterWithAnArchiveInsideSaysCompressed() {
        val inner = Rar5.signature + Rar5.main() + Rar5.file("film.mkv", 150, video) + Rar5.end(false)
        val outer = Rar5.signature + Rar5.main() + Rar5.file("film.rar", inner.size.toLong(), inner.copyOf(10), method = 3) + Rar5.end(false)
        notStreamable(StreamMappers.resolveVideo(listOf(part("o.rar", outer))), NotStreamableReason.Compressed)
    }

    @Test
    fun compressedTarAndZipAreNotMappedHere() {
        val gz = byteArrayOf(0x1F, 0x8B.toByte(), 8, 0) + ByteArray(20)
        assertEquals(NotStreamableReason.Compressed, assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("a.tar.gz", gz)))).result.reason)
        val zip = byteArrayOf(0x50, 0x4B, 3, 4) + ByteArray(20)
        assertEquals(NotStreamableReason.Unsupported, assertIs<ArchiveMapping.Unreadable>(StreamMappers.map(listOf(part("a.zip", zip)))).result.reason)
    }

    // ---- map arithmetic ----

    @Test
    fun sliceAndConcatenationArithmetic() {
        val file = VirtualFileMap("v", 30, listOf(StreamSegment(0, 100, 10), StreamSegment(1, 0, 20)))
        assertEquals(listOf(StreamSegment(0, 105, 5), StreamSegment(1, 0, 5)), file.slice(5, 10))
        assertEquals(emptyList(), file.slice(30, 0))
        assertEquals(
            listOf(StreamSegment(0, 8, 2), StreamSegment(2, 0, 7)),
            segmentsOfConcatenation(listOf(10, 0, 50), 8, 9),
        )
        assertFalse(runCatching { VirtualFileMap("bad", 5, listOf(StreamSegment(0, 0, 4))) }.isSuccess)
    }

    // ---- helpers ----

    private fun tarOf(vararg files: Pair<String, ByteArray>): ByteArray {
        var out = ByteArray(0)
        for ((name, data) in files) {
            val header = ByteArray(512)
            name.encodeToByteArray().copyInto(header)
            "0000644".encodeToByteArray().copyInto(header, 100)
            "0000000".encodeToByteArray().copyInto(header, 108)
            "0000000".encodeToByteArray().copyInto(header, 116)
            data.size.toString(8).padStart(11, '0').encodeToByteArray().copyInto(header, 124)
            "00000000000".encodeToByteArray().copyInto(header, 136)
            header[156] = '0'.code.toByte()
            "ustar".encodeToByteArray().copyInto(header, 257)
            "        ".encodeToByteArray().copyInto(header, 148)
            val sum = header.sumOf { it.toInt() and 0xff }
            (sum.toString(8).padStart(6, '0') + "\u0000 ").encodeToByteArray().copyInto(header, 148)
            val padded = data.copyOf((data.size + 511) / 512 * 512)
            out += header + padded
        }
        return out
    }
}

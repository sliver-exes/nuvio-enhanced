package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipArchiveExtractor
import com.nuvio.app.features.archive.zip.ZipDirectory
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.archive.zip.archiveOffsetOf
import com.nuvio.app.features.archive.zip.archiveRangeForRaw
import com.nuvio.app.features.archive.zip.contiguousRawBytes
import com.nuvio.app.features.archive.zip.detectEntryMapping
import com.nuvio.app.features.archive.zip.planEntryResume
import com.nuvio.app.features.archive.zip.resumePointFor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Crc32Test {
    @Test
    fun knownVector() {
        assertEquals(0xCBF43926L, Crc32.of("123456789".encodeToByteArray()))
    }

    @Test
    fun updateInPiecesEqualsOneShot() {
        val data = patternBytes(10_000)
        val crc = Crc32()
        crc.update(data, 0, 3_333)
        crc.update(data, 3_333, 6_667)
        assertEquals(Crc32.of(data), crc.value)
    }

    @Test
    fun combineMatchesWholeCrc() {
        val data = patternBytes(100_003)
        val cut = 37_001
        val a = Crc32.of(data.copyOfRange(0, cut))
        val b = Crc32.of(data.copyOfRange(cut, data.size))
        assertEquals(Crc32.of(data), Crc32.combine(a, b, (data.size - cut).toLong()))
    }

    @Test
    fun hopeCrcShape() {
        // The user's file records CRC 0x7ef870bd; a value above 2^31 must stay positive.
        assertEquals(0x7ef870bdL, Crc32(0x7ef870bdL).value)
    }
}

class ContentSnifferTest {
    private fun head(vararg values: Int, size: Int = 512): ByteArray =
        ByteArray(size).also { values.forEachIndexed { i, v -> it[i] = v.toByte() } }

    @Test
    fun detectsArchivesByMagic() {
        assertEquals(ArchiveFormat.Zip, sniffContent(head(0x50, 0x4B, 3, 4)))
        assertEquals(ArchiveFormat.Zip, sniffContent(head(0x50, 0x4B, 5, 6)))
        assertEquals(ArchiveFormat.Rar4, sniffContent(head(0x52, 0x61, 0x72, 0x21, 0x1A, 7, 0)))
        assertEquals(ArchiveFormat.Rar5, sniffContent(head(0x52, 0x61, 0x72, 0x21, 0x1A, 7, 1, 0)))
        assertEquals(ArchiveFormat.SevenZip, sniffContent(head(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)))
        assertEquals(ArchiveFormat.Gzip, sniffContent(head(0x1F, 0x8B, 8, 0)))
        assertEquals(ArchiveFormat.Xz, sniffContent(head(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0)))
        assertEquals(ArchiveFormat.Zstd, sniffContent(head(0x28, 0xB5, 0x2F, 0xFD)))
        assertTrue(sniffContent(head(0x50, 0x4B, 3, 4)).isArchive)
    }

    @Test
    fun detectsTarAtOffset257() {
        val h = ByteArray(512)
        "ustar".encodeToByteArray().copyInto(h, 257)
        assertEquals(ArchiveFormat.Tar, sniffContent(h))
    }

    @Test
    fun detectsVideoContainers() {
        assertEquals(ArchiveFormat.Matroska, sniffContent(head(0x1A, 0x45, 0xDF, 0xA3)))
        val mp4 = ByteArray(64)
        "ftyp".encodeToByteArray().copyInto(mp4, 4)
        assertEquals(ArchiveFormat.Mp4, sniffContent(mp4))
        val ts = ByteArray(400)
        ts[0] = 0x47; ts[188] = 0x47
        assertEquals(ArchiveFormat.MpegTs, sniffContent(ts))
        assertFalse(sniffContent(head(0x1A, 0x45, 0xDF, 0xA3)).isArchive)
    }

    @Test
    fun textStartingWithPKLetterIsNotZip() {
        assertEquals(ArchiveFormat.Unknown, sniffContent("PK is a text".encodeToByteArray()))
    }

    @Test
    fun namesByInnerVideo() {
        assertEquals("mkv", innerVideoExtensionFromName("https://h/x/Hope_my5.mkv.zip?token=a.b"))
        assertEquals("mp4", innerVideoExtensionFromName("Movie.MP4.RAR"))
        assertNull(innerVideoExtensionFromName("https://h/x/Hope.zip"))
        assertNull(innerVideoExtensionFromName("https://h/x/Hope.mkv"))
        assertEquals("Hope_my5.mkv", nameForInnerVideo("Hope_my5.zip", "Folder/Hope.2024.mkv"))
        assertEquals("Hope_my5.mkv", nameForInnerVideo("Hope_my5.mkv", "Hope.mkv"))
        assertEquals("Hope_my5.mp4", nameForInnerVideo("Hope_my5.zip", "Hope.mp4"))
        assertEquals("Hope_my5.zip", nameForInnerVideo("Hope_my5.zip", "readme.txt"))
    }

    @Test
    fun zipUrlHint() {
        assertTrue(isZipUrl("https://h/a/b.mkv.zip?x=1"))
        assertFalse(isZipUrl("https://h/a/b.mkv"))
        assertFalse(isZipUrl("https://h/a/b.zip.mkv"))
    }

    @Test
    fun singleVideoEntryRules() {
        fun entry(i: Int, path: String, dir: Boolean = false, enc: Boolean = false) =
            ArchiveEntry(i, path, dir, 10, 10, 0, enc)
        assertEquals(1, singleVideoEntry(listOf(entry(0, "a.nfo"), entry(1, "a.mkv"), entry(2, "dir/", dir = true)))?.index)
        assertNull(singleVideoEntry(listOf(entry(0, "a.mkv"), entry(1, "b.mp4"))))
        assertNull(singleVideoEntry(listOf(entry(0, "a.txt"))))
        assertNull(singleVideoEntry(listOf(entry(0, "a.mkv", enc = true))))
    }
}

class ZipReaderTest {
    private fun listing(bytes: ByteArray) = ZipDirectory.read(MemoryArchiveSource(bytes))

    @Test
    fun readsStoredEntries() {
        val a = patternBytes(1000, 1)
        val b = patternBytes(70_000, 2)
        val dir = listing(buildZip(listOf(storedEntry("a.txt", a), storedEntry("movie/b.mkv", b))))
        assertEquals(listOf("a.txt", "movie/b.mkv"), dir.entries.map { it.name })
        assertEquals(70_000L, dir.entries[1].uncompressedSize)
        assertEquals(Crc32.of(b), dir.entries[1].crc32)
    }

    @Test
    fun readsZip64WithDataDescriptor() {
        val payload = patternBytes(50_000, 3)
        val zip = buildZip(listOf(blockEntry("v.mkv", payload, 4096)), zip64 = true, dataDescriptor = true)
        val dir = listing(zip)
        val e = dir.entries.single()
        assertEquals(50_000L, e.uncompressedSize)
        assertEquals(storedBlockDeflate(payload, 4096).size.toLong(), e.compressedSize)
        assertEquals(0L, e.localHeaderOffset)
        assertEquals(Crc32.of(payload), e.crc32)
    }

    @Test
    fun findsEocdBehindAComment() {
        val dir = listing(buildZip(listOf(storedEntry("a.bin", patternBytes(10))), comment = "made by a test"))
        assertEquals("made by a test", dir.comment)
        assertEquals(1, dir.entries.size)
    }

    @Test
    fun rejectsNonZip() {
        assertFailsWith<ArchiveFormatException> { listing(patternBytes(5000)) }
        assertFailsWith<ArchiveFormatException> { listing(ByteArray(10)) }
    }

    @Test
    fun readsDirectoryFromTailOnly() {
        val zip = buildZip(listOf(storedEntry("v.mkv", patternBytes(300_000))))
        val reads = ArrayList<Pair<Long, Int>>()
        val spy = object : ArchiveByteSource {
            private val inner = MemoryArchiveSource(zip)
            override val length get() = inner.length
            override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
                reads += offset to count
                return inner.readAt(offset, buffer, bufferOffset, count)
            }
            override fun close() = Unit
        }
        ZipDirectory.read(spy)
        // One read of the tail is enough for a small directory; nothing touches the 300 KB of data.
        assertEquals(1, reads.size)
        assertTrue(reads.all { (offset, count) -> offset + count == zip.size.toLong() })
    }

    @Test
    fun extractsEveryMethod() {
        val stored = patternBytes(20_000, 4)
        val blocks = patternBytes(50_001, 5)
        val zip = buildZip(
            listOf(
                storedEntry("s.mkv", stored),
                blockEntry("b.mkv", blocks, 8192),
                deflatedEntry("d.txt"),
            ),
            zip64 = true,
            dataDescriptor = true,
        )
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        val expected = listOf(stored, blocks, fixturePayload())
        session.listing.entries.forEachIndexed { i, entry ->
            val out = MemoryArchiveOutput()
            val result = session.extract(entry, out)
            val ok = assertIs<ExtractResult.Success>(result)
            assertTrue(ok.crcChecked)
            assertContentEquals(expected[i], out.bytes(), "entry ${entry.path}")
        }
    }

    @Test
    fun corruptDataFailsTheCrcAndKeepsNothingCommitted() {
        val payload = patternBytes(10_000, 6)
        val zip = buildZip(listOf(storedEntry("v.mkv", payload)))
        zip[100] = (zip[100].toInt() xor 0x55).toByte()
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        val out = MemoryArchiveOutput()
        assertIs<ExtractResult.CrcMismatch>(session.extract(session.listing.entries.single(), out))
        assertFalse(out.committed)
    }

    @Test
    fun cancelStopsBetweenChunks() {
        val zip = buildZip(listOf(storedEntry("v.mkv", patternBytes(2_000_000))))
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        var polls = 0
        val result = session.extract(session.listing.entries.single(), MemoryArchiveOutput(), ArchiveCancel { ++polls > 2 })
        assertIs<ExtractResult.Cancelled>(result)
    }

    @Test
    fun encryptedEntryAsksForPassword() {
        val zip = buildZip(listOf(FixtureEntry("v.mkv", 0, patternBytes(100), patternBytes(100), encrypted = true)))
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        assertTrue(session.listing.entries.single().isEncrypted)
        assertIs<ExtractResult.PasswordRequired>(session.extract(session.listing.entries.single(), MemoryArchiveOutput()))
    }

    @Test
    fun resumesEveryMappingFromAPartialOutput() {
        val stored = patternBytes(60_000, 8)
        val blocks = patternBytes(60_001, 9)
        val zip = buildZip(
            listOf(storedEntry("s.mkv", stored), blockEntry("b.mkv", blocks, 4096), deflatedEntry("d.txt")),
        )
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        val expected = listOf(stored, blocks, fixturePayload())
        session.listing.entries.forEachIndexed { i, entry ->
            // 12,345 bytes already on disk (not on a block boundary), as after a dropped connection.
            val out = MemoryArchiveOutput(expected[i].copyOf(12_345))
            val ok = assertIs<ExtractResult.Success>(session.extract(entry, out))
            assertTrue(ok.crcChecked)
            assertContentEquals(expected[i], out.bytes(), entry.path)
        }
    }

    @Test
    fun aWrongPartialOutputIsCaughtByTheCrc() {
        val blocks = patternBytes(60_001, 9)
        val zip = buildZip(listOf(blockEntry("b.mkv", blocks, 4096)))
        val session = ZipArchiveExtractor().open(MemoryArchiveSource(zip))
        val wrongPrefix = blocks.copyOf(20_000).also { it[5] = (it[5].toInt() xor 1).toByte() }
        assertIs<ExtractResult.CrcMismatch>(session.extract(session.listing.entries.single(), MemoryArchiveOutput(wrongPrefix)))
    }

    @Test
    fun registryOpensZipBySniffing() {
        val zip = buildZip(listOf(storedEntry("a.bin", patternBytes(10))))
        val session = ArchiveExtractors.open(MemoryArchiveSource(zip))
        assertNotNull(session)
        assertEquals(ArchiveFormat.Zip, session.listing.format)
        assertNull(ArchiveExtractors.open(MemoryArchiveSource(patternBytes(100))))
    }
}

class EntryMappingTest {
    /** Shaped like the user's file: deflate made of equal stored blocks, data not at offset 0. */
    private fun blockZip(size: Int, blockLength: Int): Pair<ByteArray, ByteArray> {
        val payload = patternBytes(size, 11)
        return payload to buildZip(listOf(blockEntry("Hope.mkv", payload, blockLength)), zip64 = true, dataDescriptor = true)
    }

    @Test
    fun detectsStoredBlocksAndMapsOffsets() {
        val (payload, zip) = blockZip(100_000, 32_768)
        val source = MemoryArchiveSource(zip)
        val record = ZipDirectory.read(source).entries.single()
        val mapping = assertIs<ZipEntryMapping.StoredBlocks>(detectEntryMapping(source, record))
        assertEquals(32_768, mapping.blockLength)
        // data offset = 30 + name(8) + zip64 extra(20), as the real file's is 30 + 134 + 163 = 327
        assertEquals(58L, mapping.dataOffset)
        for (raw in listOf(0L, 1L, 32_767L, 32_768L, 65_535L, 65_536L, 99_999L)) {
            assertEquals(payload[raw.toInt()], zip[mapping.archiveOffsetOf(raw).toInt()], "raw $raw")
        }
    }

    @Test
    fun mappingFormulaMatchesTheRealFile() {
        // From the probe: data at 327, 32,768-byte blocks, block k=1000 header at 327 + 1000 * 32,773.
        val m = ZipEntryMapping.StoredBlocks(327, 32_768, 15_454_078_965L, 15_456_437_075L)
        assertEquals(327L + 5, m.archiveOffsetOf(0))
        assertEquals(327L + 1000 * 32_773L + 5, m.archiveOffsetOf(1000L * 32_768))
        assertEquals(327L + 471_621L * 32_773 + 5, m.archiveOffsetOf(471_621L * 32_768))
        // 471,622 blocks: the last holds 15,454,078,965 - 471,621 * 32,768 = 2,037 bytes.
        assertEquals(2_037L, m.contiguousRawBytes(471_621L * 32_768))
        assertEquals(15_456_437_075L - 15_454_078_965L, 471_622L * 5)
    }

    @Test
    fun rangesAndResumePointsFollowBlocks() {
        val m = ZipEntryMapping.StoredBlocks(100, 1000, 3500, 3520)
        assertEquals(1000L, m.contiguousRawBytes(0))
        assertEquals(1L, m.contiguousRawBytes(999))
        assertEquals(500L, m.contiguousRawBytes(3000))
        assertEquals(2000L, m.resumePointFor(2999))
        assertEquals(3000L, m.resumePointFor(3000))
        val range = m.archiveRangeForRaw(1500, 3200)
        // starts at the header of block 1, ends after the whole last block touched (block 3 holds 500 bytes)
        assertEquals(100L + 1005, range.first)
        assertEquals(100L + 3 * 1005 + 5 + 500 - 1, range.last)
        val whole = m.archiveRangeForRaw(0, 3500)
        assertEquals(100L, whole.first)
        assertEquals(100L + 3520 - 1, whole.last)
    }

    @Test
    fun plainEntryIsIdentity() {
        val m = ZipEntryMapping.Plain(77, 500)
        assertEquals(77L + 123, m.archiveOffsetOf(123))
        assertEquals(377L, m.contiguousRawBytes(123))
        assertEquals(123L, m.resumePointFor(123))
    }

    @Test
    fun unevenBlocksAreNotStoredBlockLayout() {
        val payload = patternBytes(10_000, 12)
        val uneven = ByteSink().apply {
            // First block 4000 bytes, then 3000: sizes differ, so arithmetic cannot map it.
            u8(0); u16(4000); u16(4000.inv() and 0xFFFF); bytes(payload.copyOfRange(0, 4000))
            u8(0); u16(3000); u16(3000.inv() and 0xFFFF); bytes(payload.copyOfRange(4000, 7000))
            u8(1); u16(3000); u16(3000.inv() and 0xFFFF); bytes(payload.copyOfRange(7000, 10000))
        }.toByteArray()
        val zip = buildZip(listOf(FixtureEntry("v.mkv", 8, payload, uneven)))
        val source = MemoryArchiveSource(zip)
        val record = ZipDirectory.read(source).entries.single()
        assertIs<ZipEntryMapping.Compressed>(detectEntryMapping(source, record))
    }

    @Test
    fun realDeflateIsCompressed() {
        val zip = buildZip(listOf(deflatedEntry("d.txt")))
        val source = MemoryArchiveSource(zip)
        val record = ZipDirectory.read(source).entries.single()
        assertIs<ZipEntryMapping.Compressed>(detectEntryMapping(source, record))
    }

    @Test
    fun resumePlans() {
        val blocks = ZipEntryMapping.StoredBlocks(100, 1000, 3500, 3520)
        val plan = planEntryResume(blocks, 2500)
        assertEquals(2000L, plan.rawStart)
        assertEquals(2000L, plan.truncateTo)
        assertEquals(100L + 2 * 1005, plan.archiveStart)
        assertTrue(plan.needsCrcReadback)
        val fresh = planEntryResume(blocks, 0)
        assertFalse(fresh.needsCrcReadback)
        val compressed = planEntryResume(ZipEntryMapping.Compressed(100, 400, 9000), 5000)
        assertEquals(0L, compressed.rawStart)
        assertEquals(5000L, compressed.skipOutput)
        assertEquals(5000L, compressed.truncateTo)
        assertEquals(100L, compressed.archiveStart)
    }

    @Test
    fun peekFindsTheOneVideo() {
        val payload = patternBytes(40_000, 13)
        val zip = buildZip(listOf(storedEntry("readme.nfo", patternBytes(50)), blockEntry("Show.S01E01.mkv", payload, 8192)))
        val peek = peekZip(MemoryArchiveSource(zip))
        val plan = assertNotNull(peek.video)
        assertEquals("Show.S01E01.mkv", plan.entryName)
        assertEquals(1, plan.entryIndex)
        assertEquals(40_000L, plan.videoSize)
        assertTrue(plan.randomAccess)
        assertEquals(Crc32.of(payload), plan.crc32)
        val two = peekZip(MemoryArchiveSource(buildZip(listOf(storedEntry("a.mkv", patternBytes(10)), storedEntry("b.mp4", patternBytes(10))))))
        assertNull(two.video)
    }
}

class ArchiveSegmentsTest {
    @Test
    fun segmentsAlignToBlocks() {
        val m = ZipEntryMapping.StoredBlocks(0, 1000, 1_000_000, 1_005_000)
        val segments = planEntrySegments(m, 0, 1_000_000, 4, 100_000)
        assertEquals(4, segments.size)
        assertEquals(0L, segments.first().start)
        assertEquals(1_000_000L, segments.last().endExclusive)
        segments.dropLast(1).forEach { assertEquals(0L, it.endExclusive % 1000) }
        segments.zipWithNext().forEach { (a, b) -> assertEquals(a.endExclusive, b.start) }
    }

    @Test
    fun tooSmallOrCompressedMeansOneConnection() {
        val m = ZipEntryMapping.StoredBlocks(0, 1000, 150_000, 150_750)
        assertTrue(planEntrySegments(m, 0, 150_000, 4, 100_000).isEmpty())
        assertTrue(planEntrySegments(ZipEntryMapping.Compressed(0, 10, 10_000_000), 0, 10_000_000, 4, 100).isEmpty())
    }

    @Test
    fun plainEntriesSplitAnywhere() {
        val segments = planEntrySegments(ZipEntryMapping.Plain(0, 1_000_001), 0, 1_000_001, 3, 1000)
        assertEquals(1_000_001L, segments.sumOf { it.length })
    }

    @Test
    fun contiguousPrefixStopsAtTheFirstGap() {
        val s = listOf(RawSegment(0, 100), RawSegment(100, 200), RawSegment(200, 300))
        assertEquals(100L + 40, contiguousRawPrefix(s, longArrayOf(100, 40, 100), 0))
        assertEquals(300L, contiguousRawPrefix(s, longArrayOf(100, 100, 100), 0))
        assertEquals(0L + 10, contiguousRawPrefix(s, longArrayOf(10, 100, 100), 0))
    }
}

class ArchiveSettingsStateTest {
    @Test
    fun deleteRules() {
        val on = ArchiveSettingsState()
        assertTrue(on.shouldDelete(1))
        assertFalse(on.copy(deleteAfterExtract = false).shouldDelete(10_000_000_000))
        val keepSmall = on.copy(keepUnderMb = 500)
        assertFalse(keepSmall.shouldDelete(499L * 1024 * 1024))
        assertTrue(keepSmall.shouldDelete(500L * 1024 * 1024))
    }

    @Test
    fun spaceCheck() {
        assertEquals(SpaceVerdict.Enough, checkExtractSpace(1_000, null))
        assertEquals(SpaceVerdict.Enough, checkExtractSpace(1_000, 1_000 + EXTRACT_SPACE_MARGIN_BYTES))
        val short = assertIs<SpaceVerdict.Short>(checkExtractSpace(1_000, 999 + EXTRACT_SPACE_MARGIN_BYTES))
        assertEquals(1_000 + EXTRACT_SPACE_MARGIN_BYTES, short.needBytes)
        assertEquals(SpaceVerdict.Enough, checkExtractSpace(1_000, EXTRACT_SPACE_MARGIN_BYTES + 200, alreadyWritten = 800))
    }
}

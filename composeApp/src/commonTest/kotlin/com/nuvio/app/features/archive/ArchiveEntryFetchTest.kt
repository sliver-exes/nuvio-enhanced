package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipEntryMapping
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val FAKE_MAGIC = "FAKEARC!".encodeToByteArray()
private val FAKE_PART_A = patternBytes(70_000, 31)
private val FAKE_PART_B = patternBytes(50_000, 32)
private val FAKE_VIDEO = FAKE_PART_A + FAKE_PART_B

/** Stands in for Part B's stored rar/7z/tar mapper: the video sits in two parts at different offsets. */
private object FakeMapper : StreamMapper {
    override val format = ArchiveFormat.Ogg
    override fun canMap(header: ByteArray) = header.size >= FAKE_MAGIC.size && header.copyOf(FAKE_MAGIC.size).contentEquals(FAKE_MAGIC)
    override fun map(probe: StreamProbe): StreamMapResult = StreamMapResult.Mapped(
        VirtualFile(
            "Movie.mkv", "video/x-matroska",
            listOf(
                VirtualSegment(SegmentSource.LocalFile("part1"), 100, FAKE_PART_A.size.toLong()),
                VirtualSegment(SegmentSource.LocalFile("part2"), 8, FAKE_PART_B.size.toLong()),
            ),
        ),
    )
}

class ArchiveEntryFetchTest {
    private val opener = SegmentOpener { src ->
        when ((src as SegmentSource.LocalFile).path) {
            "part1" -> MemoryArchiveSource(ByteArray(100) + FAKE_PART_A)
            else -> MemoryArchiveSource(ByteArray(8) + FAKE_PART_B)
        }
    }

    @BeforeTest
    fun register() = StreamMappers.register(FakeMapper)

    private fun plan(crc: Long) = ArchiveVideoPlan(
        entryName = "Movie.mkv", entryIndex = 0, method = 0, crc32 = crc,
        mapping = ZipEntryMapping.Compressed(0, FAKE_VIDEO.size.toLong(), FAKE_VIDEO.size.toLong()),
        archiveLength = 1000, format = ArchiveFormat.Ogg,
    )

    private fun run(plan: ArchiveVideoPlan, output: MemoryArchiveOutput): ExtractResult =
        ArchiveEntryFetch.run(
            source = MemoryArchiveSource(FAKE_MAGIC + ByteArray(64)),
            location = SegmentSource.LocalFile("fake"),
            displayName = "x.rar",
            plan = plan,
            output = output,
            opener = opener,
            cancel = ArchiveCancel.Never,
            onProgress = {},
        ).result

    @Test
    fun aMappedEntryIsCopiedAndCheckedByCrc() {
        val out = MemoryArchiveOutput()
        val ok = assertIs<ExtractResult.Success>(run(plan(Crc32.of(FAKE_VIDEO)), out))
        assertTrue(ok.crcChecked)
        assertContentEquals(FAKE_VIDEO, out.bytes())
    }

    @Test
    fun aPartialOutputResumesAtItsLength() {
        val out = MemoryArchiveOutput(FAKE_VIDEO.copyOf(33_333))
        assertIs<ExtractResult.Success>(run(plan(Crc32.of(FAKE_VIDEO)), out))
        assertContentEquals(FAKE_VIDEO, out.bytes())
    }

    @Test
    fun aWrongCrcIsReported() {
        assertIs<ExtractResult.CrcMismatch>(run(plan(Crc32.of(FAKE_VIDEO) xor 1L), MemoryArchiveOutput()))
    }

    @Test
    fun withoutACrcTheSizeIsChecked() {
        val out = MemoryArchiveOutput()
        val ok = assertIs<ExtractResult.Success>(run(plan(0L), out))
        assertFalse(ok.crcChecked)
        assertEquals(FAKE_VIDEO.size, out.bytes().size)
    }

    @Test
    fun cancelStopsTheCopy() {
        val result = ArchiveEntryFetch.copyVirtual(
            VirtualFile("m.mkv", "video/x-matroska", listOf(VirtualSegment(SegmentSource.LocalFile("part1"), 100, FAKE_PART_A.size.toLong()))),
            opener, null, MemoryArchiveOutput(), ArchiveCancel { true }, {},
        )
        assertIs<ExtractResult.Cancelled>(result)
    }
}

class ArchivePartNamesTest {
    private val memory = HashMap<String, String>()
    private lateinit var previous: PartNameStore

    @BeforeTest
    fun swap() {
        previous = ArchivePartNames.store
        ArchivePartNames.store = object : PartNameStore {
            override fun load(key: String) = memory[key]?.takeIf { it.isNotEmpty() }
            override fun save(key: String, value: String) { memory[key] = value }
        }
    }

    @AfterTest
    fun restore() {
        ArchivePartNames.store = previous
    }

    @Test
    fun anInnerNamedPartialIsRememberedAndForgotten() {
        ArchivePartNames.remember("Show_ab1.zip", "folder/Show.mkv")
        assertEquals("Show_ab1.mkv.part", ArchivePartNames.extraPartFor("Show_ab1.zip"))
        assertTrue(ArchivePartNames.isArchiveMode("Show_ab1.zip"))
        ArchivePartNames.forget("Show_ab1.zip")
        assertNull(ArchivePartNames.extraPartFor("Show_ab1.zip"))
        assertFalse(ArchivePartNames.isArchiveMode("Show_ab1.zip"))
    }

    @Test
    fun aRecordNamedLikeTheVideoNeedsNoExtraPartial() {
        ArchivePartNames.remember("Show.mkv", "Show.mkv")
        assertNull(ArchivePartNames.extraPartFor("Show.mkv"))
        assertTrue(ArchivePartNames.isArchiveMode("Show.mkv"))
    }
}

package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchiveListing
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchiveSession
import com.nuvio.app.features.archive.ExtractProgress
import com.nuvio.app.features.archive.ExtractResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun entry(index: Int, path: String, size: Long = 100, encrypted: Boolean = false) = ArchiveEntry(
    index = index, path = path, isDirectory = false, uncompressedSize = size, compressedSize = size, crc32 = null, isEncrypted = encrypted,
)

/** A fake archive: [files] maps entry path to the nested archive it unpacks into (a key into [world]) or plain bytes. */
private class FakeSession(val id: String, val entries: List<ArchiveEntry>, val locked: Set<String> = emptySet()) : ArchiveSession {
    var closed = false
    override val listing = ArchiveListing(ArchiveFormat.Rar5, entries)
    override fun extract(entry: ArchiveEntry, output: ArchiveOutput, cancel: ArchiveCancel, onProgress: (ExtractProgress) -> Unit): ExtractResult {
        if (entry.path in locked) return ExtractResult.PasswordRequired(wrongPassword = false)
        // The "content" of an inner archive is its session id, so openSource can find the next level.
        val bytes = "$id/${entry.path}".encodeToByteArray()
        output.write(bytes, 0, bytes.size)
        return ExtractResult.Success(bytes.size.toLong(), null, true)
    }

    override fun close() {
        closed = true
    }
}

private class MemoryOutput : ArchiveOutput {
    val data = ArrayList<Byte>()
    var committed = false
    var aborted = false
    override val length: Long get() = data.size.toLong()
    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        for (i in offset until offset + count) data.add(buffer[i])
    }

    override fun truncate(size: Long) {
        while (data.size > size) data.removeAt(data.size - 1)
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int) = -1
    override fun commit(): String = "mem".also { committed = true }
    override fun abort() {
        aborted = true
    }
}

private class MemoryScratch(val hasRoom: Boolean = true) : NestedScratch {
    val files = ArrayList<MemoryFile>()

    inner class MemoryFile : ScratchFile {
        override val output = MemoryOutput()
        var deleted = false
        override fun openSource(): ArchiveByteSource = BytesSource(output.data.toByteArray())
        override fun delete() {
            deleted = true
        }
    }

    override fun create(name: String, expectedSize: Long): ScratchFile? = if (hasRoom) MemoryFile().also { files.add(it) } else null
}

class NestedArchivesTest {
    @Test
    fun bestVideoPicksTheLargestAndSkipsSamples() {
        val entries = listOf(
            entry(0, "Release/Sample/sample.mkv", 5),
            entry(1, "Release/movie.mkv", 5000),
            entry(2, "Release/extras.mp4", 900),
            entry(3, "Release/readme.nfo", 1),
        )
        assertEquals("Release/movie.mkv", NestedArchives.bestVideo(entries)?.path)
        assertNull(NestedArchives.bestVideo(listOf(entry(0, "a/movie-sample.mkv"), entry(1, "x.txt"))))
    }

    @Test
    fun descendOnlyIntoFirstPartsAndOnlyWhileDepthAllows() {
        val entries = listOf(
            entry(0, "in.part1.rar", 10),
            entry(1, "in.part2.rar", 10),
            entry(2, "big.7z", 500),
            entry(3, "movie.r00", 10),
            entry(4, "movie.rar", 50),
            entry(5, "notes.txt"),
        )
        assertEquals(listOf("big.7z", "movie.rar", "in.part1.rar"), NestedArchives.descendInto(entries, 0).map { it.path })
        assertEquals(3, NestedArchives.descendInto(entries, 1).size)
        assertEquals(emptyList(), NestedArchives.descendInto(entries, NestedArchives.MaxDepth))
        assertEquals(2, NestedArchives.MaxDepth)
    }

    @Test
    fun findsAVideoTwoLevelsDownAndCleansUpAfterRelease() {
        val level2 = FakeSession("L2", listOf(entry(0, "film.mkv", 9000)))
        val level1 = FakeSession("L1", listOf(entry(0, "inner2.rar", 9100)))
        val level0 = FakeSession("L0", listOf(entry(0, "inner1.zip", 9200), entry(1, "info.txt")))
        val sessions = mapOf("L0/inner1.zip" to level1, "L1/inner2.rar" to level2)
        val scratch = MemoryScratch()
        val extractor = NestedExtractor(scratch, { source, _ ->
            val bytes = ByteArray(source.length.toInt()).also { source.readAt(0, it, 0, it.size) }
            sessions[bytes.decodeToString()]
        })
        val outcome = extractor.find(level0)
        val hit = assertIs<NestedOutcome.Found>(outcome).hit
        assertEquals(2, hit.depth)
        assertEquals("film.mkv", hit.entry.path)
        assertEquals(2, scratch.files.size)
        assertFalse(scratch.files.any { it.deleted })
        hit.release()
        assertTrue(scratch.files.all { it.deleted })
        assertTrue(level1.closed && level2.closed)
        assertFalse(level0.closed)
    }

    @Test
    fun stopsAtTheDepthLimit() {
        val level3 = FakeSession("L3", listOf(entry(0, "film.mkv")))
        val level2 = FakeSession("L2", listOf(entry(0, "c.rar")))
        val level1 = FakeSession("L1", listOf(entry(0, "b.rar")))
        val level0 = FakeSession("L0", listOf(entry(0, "a.rar")))
        val sessions = mapOf("L0/a.rar" to level1, "L1/b.rar" to level2, "L2/c.rar" to level3)
        val scratch = MemoryScratch()
        val extractor = NestedExtractor(scratch, { source, _ ->
            val bytes = ByteArray(source.length.toInt()).also { source.readAt(0, it, 0, it.size) }
            sessions[bytes.decodeToString()]
        })
        assertIs<NestedOutcome.NoVideo>(extractor.find(level0))
        // Everything made on the way is removed again.
        assertTrue(scratch.files.all { it.deleted })
        assertTrue(level1.closed && level2.closed)
        assertFalse(level3.closed)
    }

    @Test
    fun reportsAPasswordAndNeedsRoom() {
        val locked = FakeSession("L0", listOf(entry(0, "secret.rar", 100, encrypted = true)), locked = setOf("secret.rar"))
        val asked = NestedExtractor(MemoryScratch(), { _, _ -> null }).find(locked)
        val need = assertIs<NestedOutcome.NeedsPassword>(asked)
        assertEquals("secret.rar", need.archiveName)
        assertFalse(need.wrong)

        val roomless = NestedExtractor(MemoryScratch(hasRoom = false), { _, _ -> null }).find(FakeSession("L0", listOf(entry(0, "x.rar"))))
        assertIs<NestedOutcome.Failed>(roomless)
    }

    @Test
    fun anInnerFileThatIsNotAnArchiveIsSkipped() {
        val level0 = FakeSession("L0", listOf(entry(0, "subs.gz", 50), entry(1, "film.mkv", 10)))
        val outcome = NestedExtractor(MemoryScratch(), { _, _ -> null }).find(level0)
        // film.mkv is at level 0, so it wins before any inner archive is tried.
        assertEquals("film.mkv", assertIs<NestedOutcome.Found>(outcome).hit.entry.path)

        val noVideo = FakeSession("L0", listOf(entry(0, "subs.gz", 50)))
        assertIs<NestedOutcome.NoVideo>(NestedExtractor(MemoryScratch(), { _, _ -> null }).find(noVideo))
    }
}

package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveException
import com.nuvio.app.features.archive.ArchiveFormat
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class BytesSource(val bytes: ByteArray) : ArchiveByteSource {
    var closed = false
    override val length: Long get() = bytes.size.toLong()
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= bytes.size) return -1
        val n = minOf(count, bytes.size - offset.toInt())
        bytes.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + n)
        return n
    }

    override fun close() {
        closed = true
    }
}

class VolumeSourcesTest {
    private val names = listOf("a.part1.rar", "a.part2.rar", "a.part3.rar")

    private fun makeCleaner(
        book: ChecksumBook,
        actual: (Int) -> String,
        deleted: MutableList<Int>,
        early: Boolean = true,
    ) = VolumeCleaner(book, { index, _ -> actual(index) }, { deleted.add(it) }, early)

    @Test
    fun partIsDeletedOnlyAfterItIsFinishedAndPasses() {
        val book = ChecksumBook(ChecksumBook.parseSfv("a.part1.rar 00000001\na.part2.rar 00000002"))
        val deleted = ArrayList<Int>()
        val fetched = ArrayList<Int>()
        val volumes = SequentialVolumes(
            names,
            { index, _ -> fetched.add(index); BytesSource(ByteArray(4)) },
            makeCleaner(book, { "0000000${it + 1}" }, deleted),
        )
        volumes.open(0)
        assertEquals(emptyList(), deleted)
        volumes.finished(0)
        assertEquals(listOf(0), deleted)
        volumes.open(1)
        volumes.finished(1)
        volumes.finished(2) // not listed in the sfv: deleted without a check
        assertEquals(listOf(0, 1, 2), deleted)
        assertEquals(listOf(0, 1), fetched)
    }

    @Test
    fun failedChecksumKeepsThePartAndStopsTheRead() {
        val book = ChecksumBook(ChecksumBook.parseSfv("a.part1.rar 00000001"))
        val deleted = ArrayList<Int>()
        val cleaner = makeCleaner(book, { "deadbeef" }, deleted)
        val volumes = SequentialVolumes(names, { _, _ -> BytesSource(ByteArray(1)) }, cleaner)
        assertFailsWith<ArchiveException> { volumes.finished(0) }
        assertEquals(emptyList(), deleted)
        assertEquals("a.part1.rar", cleaner.failedPart)
        assertEquals(ChecksumVerdict.Mismatch("00000001", "deadbeef"), cleaner.firstFailure)
    }

    @Test
    fun holdQueuesDeletionsUntilReleased() {
        val deleted = ArrayList<Int>()
        val volumes = SequentialVolumes(names, { _, _ -> BytesSource(ByteArray(1)) }, makeCleaner(ChecksumBook.Empty, { "" }, deleted))
        volumes.hold(true)
        volumes.finished(0)
        volumes.finished(1)
        assertEquals(emptyList(), deleted)
        volumes.hold(false)
        assertEquals(listOf(0, 1), deleted)
        volumes.finished(2)
        assertEquals(listOf(0, 1, 2), deleted)
    }

    @Test
    fun keepModeDeletesNothingUntilFinishAll() {
        val deleted = ArrayList<Int>()
        val cleaner = makeCleaner(ChecksumBook.Empty, { "" }, deleted, early = false)
        cleaner.consumed(0, "a")
        cleaner.consumed(1, "b")
        assertEquals(emptyList(), deleted)
        cleaner.finishAll()
        assertEquals(listOf(0, 1), deleted)
    }

    @Test
    fun firstVolumeOnlyNeverFinishesAnything() {
        val deleted = ArrayList<Int>()
        val all = SequentialVolumes(names, { _, _ -> BytesSource(ByteArray(1)) }, makeCleaner(ChecksumBook.Empty, { "" }, deleted))
        val first = FirstVolumeOnly(all)
        assertEquals(1, first.count)
        first.finished(0)
        assertEquals(emptyList(), deleted)
    }

    @Test
    fun concatReadsAcrossSliceBoundaries() {
        val a = BytesSource(byteArrayOf(1, 2, 3))
        val empty = BytesSource(ByteArray(0))
        val b = BytesSource(byteArrayOf(4, 5))
        val concat = ConcatByteSource(listOf(a, empty, b))
        assertEquals(5L, concat.length)
        val out = ByteArray(5)
        var offset = 0L
        while (offset < 5) {
            val n = concat.readAt(offset, out, offset.toInt(), 5 - offset.toInt())
            assertTrue(n > 0)
            offset += n
        }
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), out)
        assertEquals(-1, concat.readAt(5, out, 0, 1))
        concat.close()
        assertTrue(a.closed && b.closed)
    }

    @Test
    fun growingSourceWaitsForBytesAndReadsOnlyWhatExists() {
        val data = ByteArray(100) { it.toByte() }
        var available = 10L
        val sleeps = ArrayList<Long>()
        val source = GrowingByteSource(
            inner = BytesSource(data),
            length = 100,
            availableBytes = { available },
            sleep = { sleeps.add(it); available += 30 },
            pollMillis = 5,
        )
        val buffer = ByteArray(40)
        // Offset 0 has bytes at once, but only 10 of them.
        assertEquals(10, source.readAt(0, buffer, 0, 40))
        assertEquals(emptyList(), sleeps)
        // Offset 10 is not there yet: it waits one poll, then 40 bytes exist.
        assertEquals(30, source.readAt(10, buffer, 0, 40))
        assertEquals(listOf(5L), sleeps)
        assertEquals(-1, source.readAt(100, buffer, 0, 1))
    }

    @Test
    fun growingSourceGivesUpWhenTheDownloadStalls() {
        val source = GrowingByteSource(BytesSource(ByteArray(10)), 10, { 0L }, sleep = {}, pollMillis = 100, stallMillis = 300)
        assertFailsWith<ArchiveException> { source.readAt(0, ByteArray(1), 0, 1) }
    }

    @Test
    fun growingSourceStopsOnCancel() {
        var cancelled = false
        val source = GrowingByteSource(
            BytesSource(ByteArray(10)), 10, { 0L },
            cancel = ArchiveCancel { cancelled },
            sleep = { cancelled = true },
        )
        val error = assertFailsWith<ArchiveException> { source.readAt(0, ByteArray(1), 0, 1) }
        assertNotNull(error.message)
        assertTrue(error.message!!.contains("Cancelled"))
    }

    @Test
    fun onlyForwardFormatsStreamWhileDownloading() {
        assertTrue(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.Tar))
        assertTrue(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.Gzip))
        assertTrue(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.Rar4))
        assertTrue(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.Rar5))
        assertFalse(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.SevenZip))
        assertFalse(StreamingPolicy.canExtractWhileDownloading(ArchiveFormat.Zip))
    }
}

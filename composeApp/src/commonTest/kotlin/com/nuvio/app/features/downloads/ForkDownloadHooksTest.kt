package com.nuvio.app.features.downloads

import com.nuvio.app.fork.ForkDownloadHooks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForkDownloadHooksTest {
    private val gb = 1024L * 1024 * 1024
    private val mb = 1024L * 1024

    @Test
    fun coverageOfASegmentedRunIsEachSegmentsFinishedPart() {
        val plan = planDownloadSegments(0, 100 * mb, maxParts = 4)
        val coverage = segmentCoverage(plan, listOf(10 * mb, 0L, 20 * mb, 5 * mb))
        assertEquals(10 * mb, coverage.runFrom(0))
        assertEquals(0L, coverage.runFrom(10 * mb))
        assertEquals(20 * mb, coverage.runFrom(plan[2].start))
        assertEquals(35 * mb, coverage.coveredBytes)
    }

    @Test
    fun coverageMergesRangesAndFindsHoles() {
        val c = ByteCoverage.of(listOf(0L to 10L, 10L to 20L, 40L to 50L, 45L to 60L))
        assertEquals(20L, c.runFrom(0))
        assertEquals(5L, c.runFrom(15))
        assertEquals(0L, c.runFrom(20))
        assertEquals(20L, c.runFrom(40))
        assertEquals(40L, c.nextStartAtOrAfter(20))
        assertEquals(null, c.nextStartAtOrAfter(60))
        assertEquals(20L, c.writeHeadBefore(30))
        assertEquals(40L, c.coveredBytes)
    }

    @Test
    fun aSegmentedRunCoversTheBytesBeforeItsFirstSegmentToo() {
        val segments = planDownloadSegments(40 * mb, 100 * mb, maxParts = 3)
        val c = segmentCoverage(segments, listOf(1 * mb, 0L, 0L))
        assertEquals(41 * mb, c.runFrom(0))
    }

    @Test
    fun hostBudgetNeverLeavesAFileBelowTwoConnectionsAndGivesThemBack() {
        val budget = DownloadHostBudget(capPerHost = 16)
        val a = budget.lease("https://cdn.example/a.mkv", 8)
        val b = budget.lease("https://cdn.example/b.mkv", 8)
        assertEquals(8, a.count)
        assertEquals(8, b.count)
        val c = budget.lease("https://cdn.example/c.mkv", 8)
        assertEquals(2, c.count, "the host is full; a new file still gets two")
        assertEquals(18, budget.usedBy("https://cdn.example/x"))
        a.release()
        a.release()
        assertEquals(10, budget.usedBy("https://cdn.example/x"))
        assertEquals(6, budget.lease("https://cdn.example/d.mkv", 8).count, "what is left of the host share")
        // Another host has its own budget.
        assertEquals(8, budget.lease("https://other.example/a.mkv", 8).count)
    }

    @Test
    fun zipUnpacksWhileDownloadingOnlyWhenTheArchiveAndItsVideoDoNotFit() {
        // 8 GB zip + 7.9 GB video need 15.9 GB + the 512 MB margin.
        assertFalse(ForkDownloadHooks.zipNeedsStreaming(freeBytes = 17 * gb, archiveLength = 8 * gb, videoSize = 8 * gb - 100 * mb))
        assertTrue(ForkDownloadHooks.zipNeedsStreaming(freeBytes = 12 * gb, archiveLength = 8 * gb, videoSize = 8 * gb - 100 * mb))
        // The video alone would fit: that is the case the entry download exists for.
        assertTrue(ForkDownloadHooks.zipNeedsStreaming(freeBytes = 9 * gb, archiveLength = 8 * gb, videoSize = 8 * gb - 100 * mb))
        // An unknown free size downloads the zip the fast way.
        assertFalse(ForkDownloadHooks.zipNeedsStreaming(freeBytes = null, archiveLength = 8 * gb, videoSize = 8 * gb))
    }

    private class Source(val total: Long) {
        val opens = mutableListOf<Long>()
        val reader = object : GrowingFileReader {
            override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
                opens += offset
                for (i in 0 until length) buffer[bufferOffset + i] = ((offset + i) % 251).toByte()
                return length
            }

            override fun close() {}
        }
    }

    private fun growing(source: Source, coverage: ByteCoverage, remote: Boolean = true) = GrowingLocalFile(
        partPath = "/d/t.part", finalPath = "/d/t", totalBytes = source.total,
        safeBytes = { 0L }, openReader = { null }, isRunning = { true },
        coverage = { coverage }, openRemote = if (remote) ({ source.reader }) else null,
    )

    @Test
    fun aSeekIntoAHoleIsFilledFromTheSourceUpToTheNextRangeOnDisk() {
        val source = Source(100 * mb)
        val file = growing(source, ByteCoverage.of(listOf(0L to 10 * mb, 60 * mb to 70 * mb)))
        val reads = GrowingRemoteReads(file)
        val buffer = ByteArray(4096)
        // A seek to 30 MB while the download runs: far from any write head, so it is fetched.
        assertEquals(4096, reads.read(30 * mb, running = true, buffer = buffer, offset = 0, wanted = 4096))
        assertEquals(listOf(30 * mb), source.opens)
        assertEquals(((30 * mb) % 251).toByte(), buffer[0])
        // Next to a range that is on disk it stops at that range.
        assertEquals(1000, reads.read(60 * mb - 1000, running = true, buffer = buffer, offset = 0, wanted = 4096))
    }

    @Test
    fun aPlayerRightBehindAWriteHeadWaitsForTheDownloadButAPausedOneFetches() {
        val source = Source(100L * 1024 * 1024)
        val file = growing(source, ByteCoverage.of(listOf(0L to 10_000L)))
        val reads = GrowingRemoteReads(file)
        val buffer = ByteArray(4096)
        assertEquals(0, reads.read(10_000, running = true, buffer = buffer, offset = 0, wanted = 4096))
        assertTrue(reads.read(10_000, running = false, buffer = buffer, offset = 0, wanted = 4096) > 0)
    }

    @Test
    fun noSourceMeansNoRemoteReadsAndBytesOnDiskNeverGoToTheSource() {
        val source = Source(1000)
        val none = GrowingRemoteReads(growing(source, ByteCoverage.of(listOf(0L to 100L)), remote = false))
        assertEquals(0, none.read(500, running = false, buffer = ByteArray(10), offset = 0, wanted = 10))
        val some = GrowingRemoteReads(growing(source, ByteCoverage.of(listOf(0L to 100L))))
        assertEquals(0, some.read(50, running = false, buffer = ByteArray(10), offset = 0, wanted = 10))
        assertTrue(source.opens.isEmpty())
    }
}

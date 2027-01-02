package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadSegmentsTest {
    private val mb = 1024L * 1024

    @Test
    fun splitsABigFileIntoContiguousSegmentsOfAtLeastTwentyMegabytes() {
        val total = 101 * mb + 3
        val plan = planDownloadSegments(0, total)
        assertEquals(5, plan.size)
        assertTrue(plan.all { it.length >= 20 * mb })
        assertEquals(0L, plan.first().start)
        assertEquals(total - 1, plan.last().endInclusive)
        plan.zipWithNext().forEach { (left, right) -> assertEquals(left.endInclusive + 1, right.start) }
        assertEquals(total, plan.sumOf { it.length })
        assertTrue(plan.maxOf { it.length } - plan.minOf { it.length } <= 1)
    }

    @Test
    fun plansOnlyTheRemainderWhenResuming() {
        val plan = planDownloadSegments(40 * mb, 100 * mb)
        assertEquals(40 * mb, plan.first().start)
        assertEquals(60 * mb, plan.sumOf { it.length })
    }

    @Test
    fun usesFewerSegmentsOrNoneWhenTheRestIsSmall() {
        assertEquals(emptyList(), planDownloadSegments(0, 30 * mb))
        assertEquals(2, planDownloadSegments(0, 40 * mb).size)
        assertEquals(8, planDownloadSegments(0, 4000 * mb).size)
        assertEquals(16, planDownloadSegments(0, 4000 * mb, maxParts = SEGMENT_COUNT_MAX).size)
        assertEquals(emptyList(), planDownloadSegments(0, 10 * mb))
        assertEquals(emptyList(), planDownloadSegments(95 * mb, 100 * mb))
        assertEquals(emptyList(), planDownloadSegments(100 * mb, 100 * mb))
    }

    @Test
    fun prefixStopsAtTheFirstUnfinishedSegment() {
        val plan = planDownloadSegments(0, 80 * mb)
        val first = plan[0].length
        assertEquals(0L, contiguousSegmentPrefix(plan, LongArray(4), 0))
        assertEquals(first + 5, contiguousSegmentPrefix(plan, longArrayOf(first, 5, 0, 0), 0))
        // A finished segment behind an unfinished one does not count.
        assertEquals(7L, contiguousSegmentPrefix(plan, longArrayOf(7, plan[1].length, plan[2].length, 0), 0))
        assertEquals(80 * mb, contiguousSegmentPrefix(plan, LongArray(4) { plan[it].length }, 0))
    }

    @Test
    fun torrentSegmentsShareTheEngineWorkers() {
        assertEquals(6, torrentSegmentCount(0))
        assertEquals(6, torrentSegmentCount(1))
        assertEquals(4, torrentSegmentCount(2))
        assertEquals(2, torrentSegmentCount(3))
        assertEquals(2, torrentSegmentCount(8))
    }

    @Test
    fun aTorrentFileIsCutIntoSixSegments() {
        val plan = planDownloadSegments(0, 3000 * mb, maxParts = torrentSegmentCount(1))
        assertEquals(6, plan.size)
        assertEquals(3000 * mb, plan.sumOf { it.length })
    }
}

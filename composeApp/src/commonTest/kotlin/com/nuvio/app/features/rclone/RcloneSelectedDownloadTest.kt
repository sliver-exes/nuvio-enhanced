package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals

class RcloneSelectedDownloadTest {
    private fun file(n: Int, size: Long) = RcloneLiveLogic.hitFor("r", "Show/Season 1/Show.S01E0$n.mkv", size)

    @Test
    fun twoOfFiveFilesGiveACountAndSizeOfThoseTwo() {
        val five = (1..5).map { file(it, it * 100L) }
        val plan = RcloneSelectedDownloadLogic.select(listOf(five[1], five[3]), emptySet())
        assertEquals(2, plan.count)
        assertEquals(600L, plan.totalBytes)
        assertEquals(0, plan.skipped)
        assertEquals(listOf(five[1].path, five[3].path), plan.files.map { it.path })
    }

    @Test
    fun filesDownloadedOrQueuedAreSkippedAndDuplicatesCountOnce() {
        val a = file(1, 100)
        val b = file(2, 200)
        val plan = RcloneSelectedDownloadLogic.select(listOf(a, a, b), setOf(RclonePaths.videoId(a.remote, a.path)))
        assertEquals(listOf(b.path), plan.files.map { it.path })
        assertEquals(1, plan.skipped)
        assertEquals(200L, plan.totalBytes)
    }

    @Test
    fun nothingSelectedIsAnEmptyPlan() {
        assertEquals(0, RcloneSelectedDownloadLogic.select(emptyList(), emptySet()).count)
    }
}

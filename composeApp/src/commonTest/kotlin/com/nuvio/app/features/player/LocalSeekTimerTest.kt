package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalSeekTimerTest {
    private var now = 1_000L
    private val timer = LocalSeekTimer { now }

    @Test
    fun reportsTheTimeBetweenSeekAndSettle() {
        timer.begin(fromMs = 600_000, toMs = 590_000)
        now += 1_432
        assertEquals(
            "local seek from 600000 ms to 590000 ms took 1432 ms (engine=ExoPlayer source=content)",
            timer.settle("ExoPlayer", "content"),
        )
    }

    @Test
    fun nothingToReportWithoutASeek() {
        assertNull(timer.settle("ExoPlayer", "content"))
    }

    @Test
    fun aSeekIsReportedOnce() {
        timer.begin(10, 0)
        timer.settle("libmpv", "content")
        assertNull(timer.settle("libmpv", "content"))
    }

    @Test
    fun rapidSeeksKeepTheFirstStartAndTheLastTarget() {
        timer.begin(fromMs = 100_000, toMs = 90_000)
        now += 300
        timer.begin(fromMs = 90_000, toMs = 80_000)
        now += 700
        assertEquals(
            "local seek from 100000 ms to 80000 ms took 1000 ms (engine=libmpv source=file seeks=2)",
            timer.settle("libmpv", "file"),
        )
    }

    @Test
    fun cancelDropsThePendingSeek() {
        timer.begin(1, 2)
        timer.cancel()
        assertNull(timer.settle("ExoPlayer", "file"))
    }

    @Test
    fun schemeNeverIncludesThePath() {
        assertEquals("content", sourceScheme("content://com.android.externalstorage.documents/tree/a/document/b"))
        assertEquals("file", sourceScheme("FILE:///data/x.mkv"))
        assertEquals("unknown", sourceScheme("no-scheme"))
    }
}

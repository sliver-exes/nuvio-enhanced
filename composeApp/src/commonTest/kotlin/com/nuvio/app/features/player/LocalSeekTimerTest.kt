package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalSeekTimerTest {
    private var now = 1_000L
    private val exo = LocalSeekTimer("ExoPlayer", listOf("firstFrame", "ready")) { now }
    private val mpv = LocalSeekTimer("libmpv", listOf("restart")) { now }

    @Test
    fun exoLineCarriesTargetFirstFrameAndReady() {
        exo.begin(fromMs = 600_000, toMs = 590_000)
        now += 400
        assertNull(exo.mark("firstFrame", "content"))
        now += 1_032
        assertEquals(
            "local seek from 600000 ms to 590000 ms: target=590000 ms firstFrame=400 ms ready=1432 ms (engine=ExoPlayer source=content)",
            exo.mark("ready", "content"),
        )
    }

    @Test
    fun readyBeforeFirstFrameIsFine() {
        exo.begin(10, 0)
        now += 5
        assertNull(exo.mark("ready", "file"))
        now += 5
        assertEquals(
            "local seek from 10 ms to 0 ms: target=0 ms firstFrame=10 ms ready=5 ms (engine=ExoPlayer source=file)",
            exo.mark("firstFrame", "file"),
        )
    }

    @Test
    fun mpvLineCarriesTheRestartTime() {
        mpv.begin(100_000, 90_000)
        now += 250
        assertEquals(
            "local seek from 100000 ms to 90000 ms: target=90000 ms restart=250 ms (engine=libmpv source=content)",
            mpv.mark("restart", "content"),
        )
    }

    @Test
    fun nothingPendingMeansNoLine() {
        assertNull(mpv.mark("restart", "content"))
    }

    @Test
    fun aSeekIsReportedOnce() {
        mpv.begin(1, 0)
        mpv.mark("restart", "content")
        assertNull(mpv.mark("restart", "content"))
    }

    @Test
    fun rapidSeeksKeepTheFirstStartAndTheLastTarget() {
        mpv.begin(100_000, 90_000)
        now += 300
        mpv.begin(90_000, 80_000)
        now += 700
        assertEquals(
            "local seek from 100000 ms to 80000 ms: target=80000 ms restart=1000 ms (engine=libmpv source=file seeks=2)",
            mpv.mark("restart", "file"),
        )
    }

    @Test
    fun cancelDropsThePendingSeek() {
        mpv.begin(1, 2)
        mpv.cancel()
        assertNull(mpv.mark("restart", "file"))
    }

    @Test
    fun schemeNeverIncludesThePath() {
        assertEquals("content", sourceScheme("content://com.android.externalstorage.documents/tree/a/document/b"))
        assertEquals("file", sourceScheme("FILE:///data/x.mkv"))
        assertEquals("unknown", sourceScheme("no-scheme"))
    }
}

package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class YieldPacerTest {
    @Test
    fun noPauseWhilePlayerIsNotReadingTheSource() {
        val pacer = YieldPacer { false }
        repeat(100) { assertEquals(0L, pacer.pauseAfter(16 * 1024)) }
    }

    @Test
    fun pausesOncePer64KbWhileThePlayerReadsTheSource() {
        val pacer = YieldPacer { true }
        // Chunks of 16 KB: 3 go on at once, the 4th (64 KB in total) waits 25 ms.
        val waits = List(8) { pacer.pauseAfter(16 * 1024) }
        assertEquals(listOf(0L, 0L, 0L, 25L, 0L, 0L, 0L, 25L), waits)
    }

    @Test
    fun aConnectionIsHeldToAboutTwoAndAHalfMegabytesPerSecondWhileYielding() {
        // The simulated transfer: 24 MB in 48 KB chunks, each pause adds its delay to the clock.
        val pacer = YieldPacer { true }
        var waitedMs = 0L
        var bytes = 0L
        while (bytes < 24L * 1024 * 1024) {
            waitedMs += pacer.pauseAfter(48 * 1024)
            bytes += 48 * 1024
        }
        val mbPerSecond = bytes / 1048576.0 / (waitedMs / 1000.0)
        // 64 KB per 25 ms = 2.5 MiB/s per connection, the Android figure (DownloadSegments.kt delay(YIELD_PAUSE_MS)).
        assertEquals(true, mbPerSecond in 2.4..2.6, "got $mbPerSecond MiB/s")
    }

    @Test
    fun aLargeDeliveryOwesOnePausePer64Kb() {
        val pacer = YieldPacer { true }
        assertEquals(100L, pacer.pauseAfter(256 * 1024))
    }

    @Test
    fun yieldStopsTheMomentThePlayerStops() {
        var playing = true
        val pacer = YieldPacer { playing }
        assertEquals(25L, pacer.pauseAfter(64 * 1024))
        playing = false
        assertEquals(0L, pacer.pauseAfter(64 * 1024))
    }
}

package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadStreamingPriorityTest {
    @AfterTest
    fun reset() = StreamingPriority.onPlaybackStopped()

    private fun play(loading: Boolean = false, aheadMs: Long) =
        StreamingPriority.onPlayback(loading, positionMs = 100_000L, bufferedPositionMs = 100_000L + aheadMs)

    @Test
    fun healthyBufferKeepsDownloadsRunning() {
        play(aheadMs = 20_000L)
        assertFalse(StreamingPriority.yielding.value)
    }

    @Test
    fun bufferingPauses() {
        play(loading = true, aheadMs = 60_000L)
        assertTrue(StreamingPriority.yielding.value)
    }

    @Test
    fun lowBufferPausesAndResumesOnlyAboveHysteresis() {
        play(aheadMs = 14_000L)
        assertTrue(StreamingPriority.yielding.value)
        play(aheadMs = 20_000L)
        assertTrue(StreamingPriority.yielding.value)
        play(aheadMs = 30_000L)
        assertTrue(StreamingPriority.yielding.value)
        play(aheadMs = 31_000L)
        assertFalse(StreamingPriority.yielding.value)
        play(aheadMs = 20_000L)
        assertFalse(StreamingPriority.yielding.value)
        play(aheadMs = 10_000L)
        assertTrue(StreamingPriority.yielding.value)
    }

    @Test
    fun stoppingPlaybackResumesImmediately() {
        play(loading = true, aheadMs = 0L)
        assertTrue(StreamingPriority.yielding.value)
        StreamingPriority.onPlaybackStopped()
        assertFalse(StreamingPriority.yielding.value)
    }

    @Test
    fun nextYieldingIsPure() {
        assertEquals(true, StreamingPriority.nextYielding(false, true, 99_000L))
        assertEquals(false, StreamingPriority.nextYielding(true, false, 31_000L))
    }
}

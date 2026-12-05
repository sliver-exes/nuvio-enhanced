package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadStreamingPriorityTest {
    private var now = 1_000_000L

    init {
        StreamingPriority.clockMs = { now }
    }

    @AfterTest
    fun reset() = StreamingPriority.onPlaybackStopped()

    private fun play(loading: Boolean = false, aheadMs: Long) =
        StreamingPriority.onPlayback(loading, positionMs = 100_000L, bufferedPositionMs = 100_000L + aheadMs)

    @Test
    fun healthyBufferLeavesDownloadsUncapped() {
        play(aheadMs = 20_000L)
        assertFalse(StreamingPriority.isConstrained())
    }

    @Test
    fun bufferingConstrains() {
        play(loading = true, aheadMs = 60_000L)
        assertTrue(StreamingPriority.isConstrained())
    }

    @Test
    fun lowBufferConstrainsAndReleasesOnlyAboveHysteresis() {
        play(aheadMs = 14_000L)
        assertTrue(StreamingPriority.isConstrained())
        play(aheadMs = 30_000L)
        assertTrue(StreamingPriority.isConstrained())
        play(aheadMs = 31_000L)
        assertFalse(StreamingPriority.isConstrained())
        play(aheadMs = 20_000L)
        assertFalse(StreamingPriority.isConstrained())
        play(aheadMs = 10_000L)
        assertTrue(StreamingPriority.isConstrained())
    }

    @Test
    fun stoppingPlaybackReleasesImmediately() {
        play(loading = true, aheadMs = 0L)
        StreamingPriority.onPlaybackStopped()
        assertFalse(StreamingPriority.isConstrained())
    }

    @Test
    fun staleFlagClearsItself() {
        play(loading = true, aheadMs = 0L)
        now += StreamingPriority.STALE_MS - 1
        assertTrue(StreamingPriority.isConstrained())
        now += 1
        assertFalse(StreamingPriority.isConstrained())
    }

    @Test
    fun watchedDownloadIsNeverThrottled() {
        play(loading = true, aheadMs = 0L)
        StreamingPriority.watch("d1")
        assertFalse(StreamingPriority.shouldThrottle("d1"))
        assertTrue(StreamingPriority.shouldThrottle("other"))
        StreamingPriority.onPlaybackStopped()
        assertFalse(StreamingPriority.shouldThrottle("other"))
    }

    @Test
    fun nextConstrainedIsPure() {
        assertEquals(true, StreamingPriority.nextConstrained(false, true, 99_000L))
        assertEquals(false, StreamingPriority.nextConstrained(true, false, 31_000L))
    }

    @Test
    fun throttleDelayHoldsTheCap() {
        val mb = 1024L * 1024L
        assertEquals(1000L, StreamingPriority.throttleDelayMs(mb, 0L))
        assertEquals(0L, StreamingPriority.throttleDelayMs(mb, 1500L))
        assertEquals(500L, StreamingPriority.throttleDelayMs(mb, 500L))
    }
}

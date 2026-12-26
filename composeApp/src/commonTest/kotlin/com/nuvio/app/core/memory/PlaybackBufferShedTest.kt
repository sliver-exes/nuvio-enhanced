package com.nuvio.app.core.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackBufferShedTest {
    @Test
    fun lowAvailableMemoryIsPressureButUnknownIsNot() {
        assertTrue(isLowAvailableMemory(LOW_AVAILABLE_MEMORY_MB - 1))
        assertFalse(isLowAvailableMemory(LOW_AVAILABLE_MEMORY_MB))
        assertFalse(isLowAvailableMemory(2048))
        assertFalse(isLowAvailableMemory(null))
    }

    @Test
    fun anUnshedPlayerFollowsTheNormalLoadControl() {
        assertTrue(shedAwareContinueLoading(shed = false, bufferedDurationUs = 100_000_000L, playbackSpeed = 1f, delegateWants = true))
        assertFalse(shedAwareContinueLoading(shed = false, bufferedDurationUs = 0L, playbackSpeed = 1f, delegateWants = false))
    }

    @Test
    fun aShedPlayerStopsReadingAheadOnceTheShortBufferIsFull() {
        assertTrue(shedAwareContinueLoading(shed = true, bufferedDurationUs = SHED_BUFFER_US - 1, playbackSpeed = 1f, delegateWants = true))
        assertFalse(shedAwareContinueLoading(shed = true, bufferedDurationUs = SHED_BUFFER_US, playbackSpeed = 1f, delegateWants = true))
        // At 2x, 12 s of media is 6 s of playing time, so it still reads.
        assertTrue(shedAwareContinueLoading(shed = true, bufferedDurationUs = 12_000_000L, playbackSpeed = 2f, delegateWants = true))
        assertFalse(shedAwareContinueLoading(shed = true, bufferedDurationUs = 0L, playbackSpeed = 1f, delegateWants = false))
    }

    @Test
    fun theBufferIsShedOnceAndResetForTheNextPlayback() {
        PlaybackBufferShed.reset()
        assertFalse(PlaybackBufferShed.isShed)
        assertTrue(PlaybackBufferShed.engage())
        assertFalse(PlaybackBufferShed.engage())
        assertTrue(PlaybackBufferShed.isShed)
        PlaybackBufferShed.reset()
        assertEquals(false, PlaybackBufferShed.isShed)
    }
}

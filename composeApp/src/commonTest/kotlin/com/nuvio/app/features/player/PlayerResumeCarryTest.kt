package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerResumeCarryTest {
    @Test
    fun pendingResumeSeekCarriesNothing() {
        assertNull(reachedPositionMs(initialSeekApplied = false, snapshotIsForActivePlayback = true, snapshotPositionMs = 0L))
    }

    @Test
    fun snapshotOfAnotherPlaybackCarriesNothing() {
        assertNull(reachedPositionMs(initialSeekApplied = true, snapshotIsForActivePlayback = false, snapshotPositionMs = 90_000L))
    }

    @Test
    fun reachedPlaybackCarriesItsPosition() {
        assertEquals(90_000L, reachedPositionMs(initialSeekApplied = true, snapshotIsForActivePlayback = true, snapshotPositionMs = 90_000L))
    }

    @Test
    fun negativePositionIsClamped() {
        assertEquals(0L, reachedPositionMs(initialSeekApplied = true, snapshotIsForActivePlayback = true, snapshotPositionMs = -5L))
    }
}

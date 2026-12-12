package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MpvBackBufferTest {
    private val mb = 1024L * 1024L

    @Test
    fun sixtySecondsAtTheAverageBitrate() {
        // 2 MB/s for 60 s is 120 MB, between the 64 MB floor and the 128 MB cap.
        assertEquals(120 * mb, mpvBackBufferBytes(2.0 * mb * 1000, 1000.0, floorBytes = 64 * mb, capBytes = 128 * mb))
    }

    @Test
    fun aLowBitrateKeepsTheOldFixedValue() {
        assertEquals(64 * mb, mpvBackBufferBytes(0.5 * mb * 1000, 1000.0, floorBytes = 64 * mb, capBytes = 128 * mb))
    }

    @Test
    fun aRemuxBitrateIsBoundedByTheCap() {
        assertEquals(128 * mb, mpvBackBufferBytes(12.0 * mb * 1000, 1000.0, floorBytes = 64 * mb, capBytes = 128 * mb))
    }

    @Test
    fun aCapBelowTheFloorNeverShrinksTheFloor() {
        assertEquals(64 * mb, mpvBackBufferBytes(12.0 * mb * 1000, 1000.0, floorBytes = 64 * mb, capBytes = 16 * mb))
    }

    @Test
    fun unknownSizeOrDurationChangesNothing() {
        assertNull(mpvBackBufferBytes(0.0, 1000.0, floorBytes = 64 * mb, capBytes = 128 * mb))
        assertNull(mpvBackBufferBytes(1e9, 0.0, floorBytes = 64 * mb, capBytes = 128 * mb))
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackSpeedOptionsTest {
    @Test
    fun pickerReachesFourTimes() {
        assertEquals(4f, PlayerPlaybackSpeedOptions.max())
        assertEquals(PlayerPlaybackSpeedOptions.sorted(), PlayerPlaybackSpeedOptions)
    }

    @Test
    fun cycleWalksUpToFourThenWrapsToNormal() {
        var speed = 1f
        val seen = mutableListOf<Float>()
        repeat(PlayerCycleSpeedOptions.size) {
            speed = nextCyclePlaybackSpeed(speed)
            seen += speed
        }
        assertEquals(listOf(1.25f, 1.5f, 2f, 3f, 4f, 1f), seen)
    }

    @Test
    fun cycleFromASpeedOffTheListGoesToTheNextStep() {
        assertEquals(2f, nextCyclePlaybackSpeed(1.75f))
        assertEquals(1f, nextCyclePlaybackSpeed(0.5f))
    }

    @Test
    fun everyCycleSpeedIsAlsoInThePicker() {
        assertTrue(PlayerPlaybackSpeedOptions.containsAll(PlayerCycleSpeedOptions))
    }

    @Test
    fun labelsStayShort() {
        assertEquals("4x", formatPlaybackSpeedLabel(4f))
        assertEquals("2.5x", formatPlaybackSpeedLabel(2.5f))
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveDurationGrowthTest {
    @Test
    fun fixedDurationIsNotLive() {
        val growth = LiveDurationGrowth()
        repeat(50) { growth.observe(5_400_000L) }
        assertFalse(growth.isLive)
    }

    @Test
    fun smallEstimateDriftIsNotLive() {
        val growth = LiveDurationGrowth()
        var duration = 5_400_000L
        repeat(200) {
            growth.observe(duration)
            duration += 200L
        }
        assertFalse(growth.isLive)
    }

    @Test
    fun steadilyGrowingDurationIsLiveAndStaysLive() {
        val growth = LiveDurationGrowth()
        var duration = 60_000L
        repeat(10) {
            growth.observe(duration)
            duration += 6_000L
        }
        assertTrue(growth.isLive)
        growth.observe(10_000L)
        assertTrue(growth.isLive)
    }

    @Test
    fun resetForgetsEarlierGrowth() {
        val growth = LiveDurationGrowth()
        var duration = 60_000L
        repeat(10) {
            growth.observe(duration)
            duration += 6_000L
        }
        growth.reset()
        assertFalse(growth.isLive)
        growth.observe(7_200_000L)
        assertFalse(growth.isLive)
    }
}

package com.nuvio.app.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParkedForegroundPullsTest {
    @Test
    fun forceSurvivesALaterPlainRequest() {
        val parked = ParkedForegroundPulls()
        parked.park(profileId = 1, force = true)
        parked.park(profileId = 1, force = false)
        assertEquals(listOf(1 to true), parked.drain())
    }

    @Test
    fun otherProfileDoesNotDropTheFirst() {
        val parked = ParkedForegroundPulls()
        parked.park(profileId = 1, force = false)
        parked.park(profileId = 2, force = false)
        assertEquals(listOf(1 to false, 2 to false), parked.drain())
    }

    @Test
    fun drainEmptiesTheQueue() {
        val parked = ParkedForegroundPulls()
        parked.park(profileId = 1, force = true)
        parked.drain()
        assertTrue(parked.drain().isEmpty())
    }
}

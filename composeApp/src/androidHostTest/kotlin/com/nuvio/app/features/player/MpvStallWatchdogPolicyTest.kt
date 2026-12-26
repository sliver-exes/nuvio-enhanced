package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvStallWatchdogPolicyTest {
    @Test
    fun limitDependsOnSource() {
        assertEquals(30_000L, MpvStallWatchdogPolicy.limitMs(loopbackSource = false, growingFileSource = false))
        assertEquals(120_000L, MpvStallWatchdogPolicy.limitMs(loopbackSource = true, growingFileSource = false))
        assertEquals(660_000L, MpvStallWatchdogPolicy.limitMs(loopbackSource = true, growingFileSource = true))
        assertEquals(660_000L, MpvStallWatchdogPolicy.limitMs(loopbackSource = false, growingFileSource = true))
    }

    @Test
    fun incomingDataCountsAsProgress() {
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(false, false, 4_096L))
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(true, false, null))
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(false, true, 0L))
        assertFalse(MpvStallWatchdogPolicy.isMakingProgress(false, false, 0L))
        assertFalse(MpvStallWatchdogPolicy.isMakingProgress(false, false, null))
    }
}

class MinIntervalGateTest {
    @Test
    fun passesOncePerInterval() {
        val gate = MinIntervalGate(250L)
        assertTrue(gate.tryPass(1_000L))
        assertFalse(gate.tryPass(1_100L))
        assertFalse(gate.tryPass(1_249L))
        assertTrue(gate.tryPass(1_250L))
    }

    @Test
    fun resetLetsTheNextOneThrough() {
        val gate = MinIntervalGate(250L)
        assertTrue(gate.tryPass(5L))
        gate.reset()
        assertTrue(gate.tryPass(6L))
    }
}

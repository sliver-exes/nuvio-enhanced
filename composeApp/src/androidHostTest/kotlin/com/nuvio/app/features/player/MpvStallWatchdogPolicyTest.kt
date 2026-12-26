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
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(false, false, MpvStallWatchdogPolicy.MIN_PROGRESS_BYTES))
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(true, false, 0L))
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(false, true, 0L))
        assertFalse(MpvStallWatchdogPolicy.isMakingProgress(false, false, 0L))
        assertFalse(MpvStallWatchdogPolicy.isMakingProgress(false, false, MpvStallWatchdogPolicy.MIN_PROGRESS_BYTES - 1))
    }

    @Test
    fun aTrickleIsNotProgressButRealDataIs() {
        val meter = MpvStallWatchdogPolicy.DataMeter()
        // 2 KB/s for 60 s is 120 KB: still stalled.
        repeat(240) { meter.add(2_048L, 250L) }
        assertFalse(MpvStallWatchdogPolicy.isMakingProgress(false, false, meter.newDataBytes))
        // 1 MB/s for one second is 1 MB: progress.
        val fast = MpvStallWatchdogPolicy.DataMeter()
        repeat(4) { fast.add(1_048_576L, 250L) }
        assertTrue(MpvStallWatchdogPolicy.isMakingProgress(false, false, fast.newDataBytes))
        fast.reset()
        assertEquals(0L, fast.newDataBytes)
        meter.add(null, 250L)
        assertEquals(120L * 1024L, meter.newDataBytes)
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

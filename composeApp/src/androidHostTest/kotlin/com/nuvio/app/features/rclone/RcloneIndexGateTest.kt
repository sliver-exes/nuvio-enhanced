package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The device gates of the quiet index: thermal, battery saver, battery and storage, as pure rules. */
class RcloneIndexGateTest {
    @Test
    fun androidThermalStopsAtModerateAndAbove() {
        // PowerManager: NONE 0, LIGHT 1, MODERATE 2, SEVERE 3, CRITICAL 4, EMERGENCY 5, SHUTDOWN 6.
        assertFalse(IndexGateLogic.androidThermalHot(0))
        assertFalse(IndexGateLogic.androidThermalHot(1))
        for (status in 2..6) assertTrue(IndexGateLogic.androidThermalHot(status), "status $status")
    }

    @Test
    fun iosThermalStopsAtFairAndAbove() {
        // NSProcessInfoThermalState: nominal 0, fair 1, serious 2, critical 3, as a number or as the entry name.
        assertFalse(IndexGateLogic.iosThermalHot("0"))
        assertFalse(IndexGateLogic.iosThermalHot("NSProcessInfoThermalStateNominal"))
        for (state in listOf("1", "2", "3", "NSProcessInfoThermalStateFair", "NSProcessInfoThermalStateSerious", "NSProcessInfoThermalStateCritical")) {
            assertTrue(IndexGateLogic.iosThermalHot(state), "state $state")
        }
        // Not recognised: not hot.
        assertFalse(IndexGateLogic.iosThermalHot("what"))
    }

    @Test
    fun lowBatteryIsFifteenPercentOrLessAndNotWhileCharging() {
        assertTrue(IndexGateLogic.batteryLow(15, charging = false))
        assertTrue(IndexGateLogic.batteryLow(1, charging = false))
        assertFalse(IndexGateLogic.batteryLow(16, charging = false))
        assertFalse(IndexGateLogic.batteryLow(5, charging = true))
        // An unknown level (-1) never holds the index back.
        assertFalse(IndexGateLogic.batteryLow(-1, charging = false))
    }

    @Test
    fun lowStorageUsesTenPercentBetween50And500Megabytes() {
        val gb = 1024L * 1024L * 1024L
        val mb = 1024L * 1024L
        // 128 GB volume: 10 percent is 12.8 GB, capped at 500 MB.
        assertTrue(IndexGateLogic.storageLow(freeBytes = 400 * mb, totalBytes = 128 * gb))
        assertFalse(IndexGateLogic.storageLow(freeBytes = 600 * mb, totalBytes = 128 * gb))
        // 2 GB volume: 10 percent is 204 MB.
        assertTrue(IndexGateLogic.storageLow(freeBytes = 200 * mb, totalBytes = 2 * gb))
        assertFalse(IndexGateLogic.storageLow(freeBytes = 210 * mb, totalBytes = 2 * gb))
        // 100 MB volume: the floor of 50 MB.
        assertTrue(IndexGateLogic.storageLow(freeBytes = 40 * mb, totalBytes = 100 * mb))
        assertFalse(IndexGateLogic.storageLow(freeBytes = 60 * mb, totalBytes = 100 * mb))
        // No size known: never holds the index back.
        assertFalse(IndexGateLogic.storageLow(freeBytes = 0, totalBytes = 0))
    }

    @Test
    fun everyConditionPausesAndAClearDeviceDoesNot() {
        assertNull(IndexGateLogic.pauseReason(IndexConditions()))
        assertEquals(IndexPause.Playback, IndexGateLogic.pauseReason(IndexConditions(playing = true)))
        assertEquals(IndexPause.Thermal, IndexGateLogic.pauseReason(IndexConditions(thermalHot = true)))
        assertEquals(IndexPause.BatterySaver, IndexGateLogic.pauseReason(IndexConditions(batterySaver = true)))
        assertEquals(IndexPause.BatteryLow, IndexGateLogic.pauseReason(IndexConditions(batteryLow = true)))
        assertEquals(IndexPause.StorageLow, IndexGateLogic.pauseReason(IndexConditions(storageLow = true)))
    }

    @Test
    fun playbackWinsWhenSeveralConditionsHold() {
        val all = IndexConditions(thermalHot = true, batterySaver = true, batteryLow = true, storageLow = true, playing = true)
        assertEquals(IndexPause.Playback, IndexGateLogic.pauseReason(all))
        assertEquals(IndexPause.Thermal, IndexGateLogic.pauseReason(all.copy(playing = false)))
    }

    @Test
    fun theGateReadsTheDeviceThroughItsSeam() {
        val before = RcloneIndexGate.read
        try {
            var hot = true
            RcloneIndexGate.read = { IndexConditions(thermalHot = hot) }
            assertEquals(IndexPause.Thermal, RcloneIndexGate.pauseReason())
            hot = false
            assertNull(RcloneIndexGate.pauseReason())
        } finally {
            RcloneIndexGate.read = before
        }
    }
}

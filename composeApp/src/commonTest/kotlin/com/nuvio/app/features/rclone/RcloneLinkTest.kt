package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneLinkTest {
    @Test
    fun linkShowsOnlyWhenNoConfigIsStored() {
        assertTrue(rcloneLinkVisible(configOnDisk = false, phase = RclonePhase.NotConnected))
        assertTrue(rcloneLinkVisible(configOnDisk = false, phase = RclonePhase.Loading))
    }

    @Test
    fun linkStaysHiddenUntilTheCheckHasAnswered() {
        assertFalse(rcloneLinkVisible(configOnDisk = null, phase = RclonePhase.NotConnected))
    }

    @Test
    fun linkHidesOnceAConfigIsLoaded() {
        assertFalse(rcloneLinkVisible(configOnDisk = true, phase = RclonePhase.NotConnected))
        RclonePhase.entries
            .filter { it != RclonePhase.Loading && it != RclonePhase.NotConnected }
            .forEach { phase -> assertFalse(rcloneLinkVisible(configOnDisk = false, phase = phase), phase.name) }
    }

    @Test
    fun settingsFocusIsOneShot() {
        RcloneSettingsFocus.consume()
        assertFalse(RcloneSettingsFocus.pending.value)
        RcloneSettingsFocus.request()
        assertTrue(RcloneSettingsFocus.pending.value)
        RcloneSettingsFocus.consume()
        assertEquals(false, RcloneSettingsFocus.pending.value)
    }
}

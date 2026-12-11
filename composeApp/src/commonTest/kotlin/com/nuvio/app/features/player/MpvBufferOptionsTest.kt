package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MpvBufferOptionsTest {
    private val custom = PlayerSettingsUiState(
        customPlaybackBuffersEnabled = true,
        playbackMinBufferSeconds = 30,
        playbackMaxBufferSeconds = 90,
        playbackRebufferSeconds = 8,
        playbackBackBufferSeconds = 15,
        playbackTargetBufferMb = 200,
    )

    @Test
    fun defaultsLeaveTheBridgeBuffer() {
        assertNull(PlayerSettingsUiState().mpvBufferOptions(targetLimitMb = 250))
    }

    @Test
    fun customValuesMapOneToOne() {
        assertEquals(
            MpvBufferOptions(
                readaheadSeconds = 90,
                resumeBelowSeconds = 30,
                rebufferSeconds = 8,
                backBufferSeconds = 15,
                maxBytes = 200L * 1024 * 1024,
            ),
            custom.mpvBufferOptions(targetLimitMb = 250),
        )
    }

    @Test
    fun minIsRaisedToTheStallBufferAndMaxToMin() {
        val options = custom.copy(
            playbackMinBufferSeconds = 5,
            playbackMaxBufferSeconds = 5,
            playbackRebufferSeconds = 20,
        ).mpvBufferOptions(targetLimitMb = 250)
        assertEquals(20, options?.resumeBelowSeconds)
        assertEquals(20, options?.readaheadSeconds)
    }

    @Test
    fun targetSizeNeverPassesTheDeviceLimit() {
        assertEquals(100L * 1024 * 1024, custom.mpvBufferOptions(targetLimitMb = 100)?.maxBytes)
    }

    @Test
    fun iosTargetLimitFollowsTheRamTier() {
        val gib = 1024L * 1024 * 1024
        assertEquals(100, iosTargetBufferLimitMb(4 * gib))
        assertEquals(100, iosTargetBufferLimitMb(6 * gib))
        assertEquals(250, iosTargetBufferLimitMb(8 * gib))
    }
}

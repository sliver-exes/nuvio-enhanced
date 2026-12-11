package com.nuvio.app.features.streams

import com.nuvio.app.features.player.PlayerSettingsUiState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamAutoPlayPolicyTest {
    @Test
    fun `reuse last link is on by default`() {
        assertTrue(PlayerSettingsUiState().streamReuseLastLinkEnabled)
    }

    @Test
    fun `a default install counts as auto play because it reuses the last link`() {
        assertTrue(StreamAutoPlayPolicy.isEffectivelyEnabled(PlayerSettingsUiState()))
    }

    @Test
    fun `turning reuse off in manual mode disables auto play again`() {
        val settings = PlayerSettingsUiState(
            streamReuseLastLinkEnabled = false,
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
        )
        assertFalse(StreamAutoPlayPolicy.isEffectivelyEnabled(settings))
    }
}

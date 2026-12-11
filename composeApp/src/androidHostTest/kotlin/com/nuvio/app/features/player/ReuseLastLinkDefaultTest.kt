package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReuseLastLinkDefaultTest {
    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
    }

    @AfterTest
    fun clearState() {
        PlayerSettingsRepository.clearLocalState()
    }

    @Test
    fun withNothingStoredTheSettingIsOn() {
        assertNull(PlayerSettingsStorage.loadStreamReuseLastLinkEnabled())
        PlayerSettingsRepository.ensureLoaded()
        assertEquals(true, PlayerSettingsRepository.uiState.value.streamReuseLastLinkEnabled)
    }

    @Test
    fun aValueTheUserTurnedOffStaysOffAfterReload() {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.setStreamReuseLastLinkEnabled(false)
        PlayerSettingsRepository.clearLocalState()
        PlayerSettingsRepository.ensureLoaded()
        assertEquals(false, PlayerSettingsRepository.uiState.value.streamReuseLastLinkEnabled)
    }

    @Test
    fun aStoredOnValueStaysOn() {
        PlayerSettingsStorage.saveStreamReuseLastLinkEnabled(true)
        PlayerSettingsRepository.ensureLoaded()
        assertEquals(true, PlayerSettingsRepository.uiState.value.streamReuseLastLinkEnabled)
    }
}

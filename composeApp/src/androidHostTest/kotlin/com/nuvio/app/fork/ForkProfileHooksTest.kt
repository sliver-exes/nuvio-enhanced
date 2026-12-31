package com.nuvio.app.fork

import android.app.Application
import android.content.Context
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.SubtitleDevicePreferencesRepository
import com.nuvio.app.features.player.SubtitleStyleState
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ForkProfileHooksTest {
    @Test
    fun profileSwitchRunsEveryProfileScopedClear() {
        val saved = ForkSyncHooks.profileScopedClears
        val calls = mutableListOf<Int>()
        try {
            assertEquals(3, saved.size) // MetaDetailsRepository, SmartDownloadsManager, BatchDownloadCoordinator
            ForkSyncHooks.profileScopedClears = listOf({ calls += 1 }, { calls += 2 }, { calls += 3 })
            ForkSyncHooks.clearProfileScopedState()
        } finally {
            ForkSyncHooks.profileScopedClears = saved
        }
        assertEquals(listOf(1, 2, 3), calls)
    }

    @Test
    fun deletingAProfileRemovesItsSubtitleStyleOnly() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_subtitle_device_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        SubtitleDevicePreferencesRepository.save(2, SubtitleStyleState(bold = true))
        SubtitleDevicePreferencesRepository.save(3, SubtitleStyleState(bold = true))
        assertNotNull(SubtitleDevicePreferencesRepository.load(2))

        ForkSyncHooks.forgetProfileLocalSettings(2)

        assertNull(SubtitleDevicePreferencesRepository.load(2))
        assertNotNull(SubtitleDevicePreferencesRepository.load(3))
    }
}

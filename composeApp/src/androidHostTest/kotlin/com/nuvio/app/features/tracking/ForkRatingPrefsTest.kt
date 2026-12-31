package com.nuvio.app.features.tracking

import android.app.Application
import android.content.Context
import com.nuvio.app.features.player.PlayerSettingsStorage
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 4.3.1 wrote these choices to the `nuvio_user_ratings` file; the 4.4.0 settings must read them as they are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ForkRatingPrefsTest {
    private val legacy get() =
        RuntimeEnvironment.getApplication().getSharedPreferences("nuvio_user_ratings", Context.MODE_PRIVATE)

    @BeforeTest
    fun setUp() {
        legacy.edit().clear().commit()
        PlayerSettingsStorage.initialize(RuntimeEnvironment.getApplication())
    }

    @Test
    fun oldKeysCarryOver() {
        legacy.edit()
            .putBoolean("in_app_rating_enabled_2", false)
            .putString("disabled_providers_2", "simkl,anilist")
            .commit()

        val loaded = ForkRatingPrefs.load(2)

        assertFalse(loaded.inAppEnabled)
        assertEquals(setOf(TrackingProviderId.SIMKL, TrackingProviderId.ANILIST), loaded.disabledProviders)
    }

    @Test
    fun aProfileThatNeverChoseKeepsRatingOnWithEveryTracker() {
        legacy.edit().putBoolean("in_app_rating_enabled_2", false).commit()

        val loaded = ForkRatingPrefs.load(3)

        assertTrue(loaded.inAppEnabled)
        assertEquals(emptySet(), loaded.disabledProviders)
    }

    @Test
    fun savedChoicesLandInTheOldKeys() {
        ForkRatingPrefsStorage.saveInAppEnabled(4, false)
        ForkRatingPrefsStorage.saveDisabledProviders(4, "trakt")

        assertEquals(false, legacy.getBoolean("in_app_rating_enabled_4", true))
        assertEquals("trakt", legacy.getString("disabled_providers_4", null))
        assertEquals(setOf(TrackingProviderId.TRAKT), ForkRatingPrefs.load(4).disabledProviders)
    }
}

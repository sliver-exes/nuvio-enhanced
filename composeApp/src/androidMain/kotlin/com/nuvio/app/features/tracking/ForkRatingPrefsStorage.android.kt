package com.nuvio.app.features.tracking

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.features.player.PlayerSettingsStorage

// Same file and keys 4.3.1's UserRatingsStorage used, so earlier choices carry over.
internal actual object ForkRatingPrefsStorage {
    private const val preferencesName = "nuvio_user_ratings"

    private fun preferences(): SharedPreferences? =
        PlayerSettingsStorage.applicationContext()?.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    private fun disabledKey(profileId: Int) = "disabled_providers_$profileId"
    private fun enabledKey(profileId: Int) = "in_app_rating_enabled_$profileId"

    actual fun loadDisabledProviders(profileId: Int): String? =
        preferences()?.getString(disabledKey(profileId), null)

    actual fun saveDisabledProviders(profileId: Int, value: String) {
        preferences()?.edit()?.putString(disabledKey(profileId), value)?.apply()
    }

    actual fun loadInAppEnabled(profileId: Int): Boolean? =
        preferences()?.takeIf { it.contains(enabledKey(profileId)) }?.getBoolean(enabledKey(profileId), true)

    actual fun saveInAppEnabled(profileId: Int, enabled: Boolean) {
        preferences()?.edit()?.putBoolean(enabledKey(profileId), enabled)?.apply()
    }
}

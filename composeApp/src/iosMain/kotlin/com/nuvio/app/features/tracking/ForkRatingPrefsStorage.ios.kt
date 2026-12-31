package com.nuvio.app.features.tracking

import platform.Foundation.NSUserDefaults

// Same keys 4.3.1's UserRatingsStorage used, so earlier choices carry over.
internal actual object ForkRatingPrefsStorage {
    private fun disabledKey(profileId: Int) = "user_ratings_disabled_providers_$profileId"
    private fun enabledKey(profileId: Int) = "user_ratings_in_app_enabled_$profileId"

    actual fun loadDisabledProviders(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(disabledKey(profileId))

    actual fun saveDisabledProviders(profileId: Int, value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = disabledKey(profileId))
    }

    actual fun loadInAppEnabled(profileId: Int): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(enabledKey(profileId)) != null) defaults.boolForKey(enabledKey(profileId)) else null
    }

    actual fun saveInAppEnabled(profileId: Int, enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(enabled, forKey = enabledKey(profileId))
    }
}

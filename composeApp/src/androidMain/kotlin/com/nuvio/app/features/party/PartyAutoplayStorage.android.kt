package com.nuvio.app.features.party

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object PartyAutoplayStorage {
    private const val preferencesName = "nuvio_party_autoplay"
    private const val enabledKey = "party_autoplay_enabled"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun load(): Boolean? {
        val prefs = preferences ?: return null
        val key = ProfileScopedKey.of(enabledKey)
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    actual fun save(enabled: Boolean) {
        preferences?.edit()?.putBoolean(ProfileScopedKey.of(enabledKey), enabled)?.apply()
    }
}

package com.nuvio.app.features.party

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object PartyAutoplayStorage {
    private const val enabledKey = "party_autoplay_enabled"

    actual fun load(): Boolean? {
        val key = ProfileScopedKey.of(enabledKey)
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(key) != null) defaults.boolForKey(key) else null
    }

    actual fun save(enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(enabled, forKey = ProfileScopedKey.of(enabledKey))
    }
}

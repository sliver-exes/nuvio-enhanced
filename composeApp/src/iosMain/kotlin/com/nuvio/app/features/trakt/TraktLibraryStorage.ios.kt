package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object TraktLibraryStorage {
    private const val payloadKey = "trakt_library_payload"
    private const val pendingSyncKey = "trakt_pending_sync_payload" // fork:sync:pending-storage

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun removeProfile(profileId: Int) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(payloadKey, profileId))
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(pendingSyncKey, profileId)) // fork:sync:pending-storage
    }

    // fork:sync:pending-storage
    actual fun loadPendingSyncPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(pendingSyncKey))

    // fork:sync:pending-storage
    actual fun savePendingSyncPayload(payload: String?) {
        val key = ProfileScopedKey.of(pendingSyncKey)
        if (payload == null) NSUserDefaults.standardUserDefaults.removeObjectForKey(key)
        else NSUserDefaults.standardUserDefaults.setObject(payload, forKey = key)
    }
}

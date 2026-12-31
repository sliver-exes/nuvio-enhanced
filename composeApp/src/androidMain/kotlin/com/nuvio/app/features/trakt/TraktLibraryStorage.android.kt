package com.nuvio.app.features.trakt

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object TraktLibraryStorage {
    private const val preferencesName = "nuvio_trakt_library"
    private const val payloadKey = "trakt_library_payload"
    private const val pendingSyncKey = "trakt_pending_sync_payload" // fork:sync:pending-storage

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun removeProfile(profileId: Int) {
        preferences
            ?.edit()
            ?.remove(ProfileScopedKey.of(payloadKey, profileId))
            ?.remove(ProfileScopedKey.of(pendingSyncKey, profileId)) // fork:sync:pending-storage
            ?.apply()
    }

    // fork:sync:pending-storage
    actual fun loadPendingSyncPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(pendingSyncKey), null)

    // fork:sync:pending-storage
    actual fun savePendingSyncPayload(payload: String?) {
        val editor = preferences?.edit() ?: return
        if (payload == null) editor.remove(ProfileScopedKey.of(pendingSyncKey))
        else editor.putString(ProfileScopedKey.of(pendingSyncKey), payload)
        editor.apply()
    }
}

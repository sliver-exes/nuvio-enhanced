package com.nuvio.app.core.sync

import android.content.Context
import android.content.SharedPreferences

actual object SyncDirtyStorage {
    private const val preferencesName = "nuvio_sync_dirty"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun isDirty(feature: String, profileId: Int): Boolean =
        preferences?.getBoolean(key(feature, profileId), false) ?: false

    actual fun setDirty(feature: String, profileId: Int, dirty: Boolean) {
        val editor = preferences?.edit() ?: return
        if (dirty) {
            editor.putBoolean(key(feature, profileId), true)
        } else {
            editor.remove(key(feature, profileId))
        }
        editor.apply()
    }

    private fun key(feature: String, profileId: Int): String = "sync_dirty_${feature}_$profileId"
}

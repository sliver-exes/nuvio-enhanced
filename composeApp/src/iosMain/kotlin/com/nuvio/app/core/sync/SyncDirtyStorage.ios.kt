package com.nuvio.app.core.sync

import platform.Foundation.NSUserDefaults

actual object SyncDirtyStorage {
    actual fun isDirty(feature: String, profileId: Int): Boolean =
        NSUserDefaults.standardUserDefaults.boolForKey(key(feature, profileId))

    actual fun setDirty(feature: String, profileId: Int, dirty: Boolean) {
        val defaults = NSUserDefaults.standardUserDefaults
        if (dirty) {
            defaults.setBool(true, forKey = key(feature, profileId))
        } else {
            defaults.removeObjectForKey(key(feature, profileId))
        }
    }

    private fun key(feature: String, profileId: Int): String = "sync_dirty_${feature}_$profileId"
}

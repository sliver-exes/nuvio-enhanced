package com.nuvio.app.core.sync

/**
 * Persisted "local edit not yet on the server" markers, one per feature and profile.
 * A marker is set when the user edits synced data and cleared only after a push succeeded,
 * so a pull never replaces edits that were made offline, interrupted or whose push failed.
 */
internal expect object SyncDirtyStorage {
    fun isDirty(feature: String, profileId: Int): Boolean
    fun setDirty(feature: String, profileId: Int, dirty: Boolean)
}

internal const val SYNC_DIRTY_COLLECTIONS = "collections"
internal const val SYNC_DIRTY_ADDONS = "addons"
internal const val SYNC_DIRTY_SETTINGS = "settings"
internal const val SYNC_DIRTY_HOME_CATALOG = "home_catalog"

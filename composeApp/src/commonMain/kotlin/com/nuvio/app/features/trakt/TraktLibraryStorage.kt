package com.nuvio.app.features.trakt

internal expect object TraktLibraryStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun removeProfile(profileId: Int)
    fun loadPendingSyncPayload(): String? // fork:sync:pending-storage
    fun savePendingSyncPayload(payload: String?) // fork:sync:pending-storage
}
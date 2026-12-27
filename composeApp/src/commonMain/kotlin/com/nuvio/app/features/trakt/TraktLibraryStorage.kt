package com.nuvio.app.features.trakt

internal expect object TraktLibraryStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun loadPendingSyncPayload(): String?
    fun savePendingSyncPayload(payload: String?)
}

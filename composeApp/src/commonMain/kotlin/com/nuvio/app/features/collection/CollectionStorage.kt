package com.nuvio.app.features.collection

internal expect object CollectionStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun loadUnreadableBackup(): String?
    fun saveUnreadableBackup(payload: String)
}

/** Copies [raw] to the side key unless a backup is already there: the first unreadable copy is never overwritten. */
internal fun backupUnreadableCollectionsPayload(
    raw: String,
    load: () -> String?,
    save: (String) -> Unit,
): Boolean {
    if (!load().isNullOrEmpty()) return false
    save(raw)
    return true
}

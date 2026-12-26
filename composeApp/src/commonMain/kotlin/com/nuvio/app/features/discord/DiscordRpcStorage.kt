package com.nuvio.app.features.discord

import com.nuvio.app.core.storage.StorageRead

/** loadToken returns null when nothing is stored and throws when the store cannot be read; saveToken throws on a failed write. */
internal expect object DiscordRpcStorage {
    fun loadSettingsPayload(): String?
    fun saveSettingsPayload(payload: String)
    fun loadUserPayload(): String?
    fun saveUserPayload(payload: String?)
    fun loadToken(): String?
    fun saveToken(token: String?)
}

/** A failed read keeps the in-memory token; a successful read is authoritative, even when empty. */
internal fun discordTokenAfterLoad(read: StorageRead<String>, inMemory: String?): String? = when (read) {
    is StorageRead.Loaded -> read.value?.takeIf { it.isNotBlank() }
    is StorageRead.Failed -> inMemory
}

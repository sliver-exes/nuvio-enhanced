package com.nuvio.app.core.storage

internal expect object AppFileCache {
    fun read(path: String): String?
    fun write(path: String, payload: String)

    /** Deletes every cached file. Used when the account's local data is wiped. */
    fun clear()
}

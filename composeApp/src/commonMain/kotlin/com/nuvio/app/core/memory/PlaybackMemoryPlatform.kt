package com.nuvio.app.core.memory

/** Memory the platform says this app can still use. Null when the platform cannot tell. */
internal expect object PlatformMemoryProbe {
    fun availableMb(): Int?
}

/** The record of the playback in progress (see [PlaybackAliveRecord]), kept across launches. Device-wide, not per profile. */
internal expect object PlaybackAliveStorage {
    fun load(): String?
    fun save(raw: String)
    fun clear()
}

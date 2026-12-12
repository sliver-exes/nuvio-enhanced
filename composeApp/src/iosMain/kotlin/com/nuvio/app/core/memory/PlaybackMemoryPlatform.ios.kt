package com.nuvio.app.core.memory

import com.nuvio.app.memoryinterop.os_proc_available_memory
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSUserDefaults

internal actual object PlatformMemoryProbe {
    /** Bytes this app may still allocate before the system kills it (`os_proc_available_memory`, iOS 13+). */
    @OptIn(ExperimentalForeignApi::class)
    actual fun availableMb(): Int? = (os_proc_available_memory() / 1048576UL).toInt()
}

internal actual object PlaybackAliveStorage {
    private const val KEY = "playback_alive_record"

    actual fun load(): String? = NSUserDefaults.standardUserDefaults.stringForKey(KEY)

    actual fun save(raw: String) {
        NSUserDefaults.standardUserDefaults.setObject(raw, forKey = KEY)
    }

    actual fun clear() {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(KEY)
    }
}

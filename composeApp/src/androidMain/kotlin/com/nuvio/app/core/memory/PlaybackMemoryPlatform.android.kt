package com.nuvio.app.core.memory

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences

internal actual object PlatformMemoryProbe {
    private var context: Context? = null

    fun initialize(context: Context) {
        this.context = context.applicationContext
    }

    /** `ActivityManager.MemoryInfo.availMem`: memory the system can still hand out, device-wide. */
    actual fun availableMb(): Int? {
        val manager = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return (info.availMem / 1048576L).toInt()
    }
}

internal actual object PlaybackAliveStorage {
    private const val PREFERENCES_NAME = "nuvio_playback_alive"
    private const val KEY = "playback_alive_record"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    actual fun load(): String? = preferences?.getString(KEY, null)

    // commit(), not apply(): the process may be killed right after the write, which is what this records.
    actual fun save(raw: String) {
        preferences?.edit()?.putString(KEY, raw)?.commit()
    }

    actual fun clear() {
        preferences?.edit()?.remove(KEY)?.commit()
    }
}

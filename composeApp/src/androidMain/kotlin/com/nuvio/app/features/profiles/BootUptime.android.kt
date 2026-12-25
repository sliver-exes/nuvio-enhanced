package com.nuvio.app.features.profiles

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

internal actual fun bootUptimeMs(): Long = SystemClock.elapsedRealtime()

internal actual fun bootId(): String = BootCount.read()

/** Reads the system's boot counter, which goes up on every reboot. */
internal object BootCount {
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun read(): String {
        val resolver = appContext?.contentResolver ?: return ""
        val count = runCatching { Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)
        return if (count >= 0) count.toString() else ""
    }
}

package com.nuvio.app.features.downloads

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * Ref-counts the transfers that are moving bytes: [acquire] runs on every [hold] (it is idempotent), and
 * [release] runs once the last holder has let go. A transfer that stops moving, fails or is paused calls
 * [release] for its id; the process-wide locks below stay held only while at least one id is held.
 */
internal class PowerHoldTracker(private val acquire: () -> Unit, private val release: () -> Unit) {
    private val holders = HashSet<String>()

    @Synchronized
    fun hold(id: String) {
        holders.add(id)
        acquire()
    }

    @Synchronized
    fun release(id: String) {
        if (holders.remove(id) && holders.isEmpty()) release()
    }

    @Synchronized
    fun isHeld(): Boolean = holders.isNotEmpty()
}

/**
 * Keeps the CPU and the Wi-Fi radio awake while any download moves bytes, so power saving does not cut the
 * connection. Shared by all parallel downloads; the wake lock also lapses by itself 30 s after the last tick.
 */
@Suppress("DEPRECATION")
internal object DownloadPowerLocks {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private val tracker = PowerHoldTracker(
        acquire = {
            runCatching { wake?.acquire(WAKE_LOCK_LAPSE_MS) }
            runCatching { wifi?.takeIf { !it.isHeld }?.acquire() }
        },
        release = {
            runCatching { wake?.takeIf { it.isHeld }?.release() }
            runCatching { wifi?.takeIf { it.isHeld }?.release() }
        },
    )

    @Synchronized
    private fun ensureLocks(context: Context) {
        if (wake != null || wifi != null) return
        val app = context.applicationContext
        wake = (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nuvio:download")
            ?.apply { setReferenceCounted(false) }
        // The low-latency mode exists from API 29; before that the high-performance one is the only full lock.
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createWifiLock(mode, "Nuvio:download")
            ?.apply { setReferenceCounted(false) }
    }

    fun hold(context: Context, id: String) {
        ensureLocks(context)
        tracker.hold(id)
    }

    fun release(id: String) = tracker.release(id)

    private const val WAKE_LOCK_LAPSE_MS = 30_000L
}

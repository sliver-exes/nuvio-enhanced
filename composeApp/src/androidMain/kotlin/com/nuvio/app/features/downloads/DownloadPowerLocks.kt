package com.nuvio.app.features.downloads

import android.content.Context
import android.os.PowerManager
import com.nuvio.app.core.network.NetworkHold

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
 * The Wi-Fi locks are the app-wide [NetworkHold] (one ref-counted holder shared with playback), taken once per
 * download id.
 */
internal object DownloadPowerLocks {
    private var wake: PowerManager.WakeLock? = null
    private val networkHeld = HashSet<String>()

    private val tracker = PowerHoldTracker(
        acquire = {
            runCatching { wake?.acquire(WAKE_LOCK_LAPSE_MS) }
        },
        release = {
            runCatching { wake?.takeIf { it.isHeld }?.release() }
        },
    )

    @Synchronized
    private fun ensureLocks(context: Context) {
        if (wake != null) return
        val app = context.applicationContext
        wake = (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nuvio:download")
            ?.apply { setReferenceCounted(false) }
    }

    fun hold(context: Context, id: String) {
        ensureLocks(context)
        tracker.hold(id)
        synchronized(networkHeld) { if (networkHeld.add(id)) NetworkHold.acquire("download:$id") }
    }

    fun release(id: String) {
        tracker.release(id)
        synchronized(networkHeld) { if (networkHeld.remove(id)) NetworkHold.release("download:$id") }
    }

    private const val WAKE_LOCK_LAPSE_MS = 30_000L
}

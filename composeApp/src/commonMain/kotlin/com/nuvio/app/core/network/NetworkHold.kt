package com.nuvio.app.core.network

/**
 * Keeps the phone's radio and CPU awake while something streams or downloads, so battery saving
 * does not cut the connection. Android holds a Wi-Fi lock and a partial wake lock; other platforms
 * do nothing. Calls are counted per [tag]: the locks stay held until every tag has released them.
 */
expect object NetworkHold {
    fun acquire(tag: String)
    fun release(tag: String)
}

/** The counting rule behind [NetworkHold]; kept platform-free so it can be tested. */
class NetworkHoldCounter {
    private val counts = HashMap<String, Int>()

    /** True when this call took the first hold, so the locks must be acquired now. */
    fun acquire(tag: String): Boolean {
        val wasIdle = counts.isEmpty()
        counts[tag] = (counts[tag] ?: 0) + 1
        return wasIdle
    }

    /** True when this call dropped the last hold, so the locks must be released now. An unmatched release is ignored. */
    fun release(tag: String): Boolean {
        val current = counts[tag] ?: return false
        if (current <= 1) counts.remove(tag) else counts[tag] = current - 1
        return counts.isEmpty()
    }

    val held: Boolean get() = counts.isNotEmpty()
}

enum class DataSaverState { Unsupported, Off, Exempt, On }

/** Android battery-optimization and Data Saver state, which can silence a connection; no-op elsewhere. */
expect object NetworkPowerSettings {
    /** Whether the platform has these settings at all; the settings row is hidden otherwise. */
    val supported: Boolean
    /** Whether the system's own "request exemption" dialog may be used (not allowed on Google Play builds). */
    val canRequestBatteryExemption: Boolean
    fun isBatteryExempt(): Boolean
    /** Opens the exemption dialog, or the battery optimization list where the dialog is not allowed. */
    fun openBatteryExemption()
    fun dataSaverState(): DataSaverState
    fun openDataSaverSettings()
}

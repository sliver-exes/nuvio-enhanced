package com.nuvio.app.features.rclone

import com.nuvio.app.core.memory.PlaybackActivity

/** Why the quiet index pauses. */
internal enum class IndexPause { Playback, Thermal, BatterySaver, BatteryLow, StorageLow }

/** What the device says right now. The platform fills everything but [playing]. */
internal data class IndexConditions(
    val thermalHot: Boolean = false,
    val batterySaver: Boolean = false,
    val batteryLow: Boolean = false,
    val storageLow: Boolean = false,
    val playing: Boolean = false,
)

/**
 * The rules of the quiet index, as plain functions so they are unit tested without a device. The index works only
 * while none of these holds: a player is open, the device is warm, battery saver (Android) or Low Power Mode (iPhone)
 * is on, the battery is low, or the storage is low.
 */
internal object IndexGateLogic {
    /** android.os.PowerManager.THERMAL_STATUS_MODERATE: light is still fine, moderate and above stop the index. */
    const val ANDROID_THERMAL_MODERATE = 2

    /**
     * NSProcessInfoThermalState on iPhone: nominal is fine; fair, serious and critical stop the index. The platform
     * hands over the state as text because Kotlin/Native imports the type differently across SDKs (a number, or an
     * enum whose entries are named NSProcessInfoThermalStateNominal, Fair, Serious, Critical): both spellings are read.
     * Anything not recognised counts as not hot, so a surprise never switches indexing off for good.
     */
    fun iosThermalHot(state: String): Boolean {
        val text = state.trim()
        return text in setOf("1", "2", "3") ||
            text.endsWith("Fair") || text.endsWith("Serious") || text.endsWith("Critical")
    }

    /** Android's own "battery low" level, in percent (Intent.ACTION_BATTERY_LOW). */
    const val BATTERY_LOW_PERCENT = 15

    private const val MB = 1024L * 1024L

    fun androidThermalHot(status: Int): Boolean = status >= ANDROID_THERMAL_MODERATE

    fun batteryLow(levelPercent: Int, charging: Boolean): Boolean = !charging && levelPercent in 0..BATTERY_LOW_PERCENT

    /**
     * Storage is low below 10 percent of the volume, kept between 50 MB and 500 MB: the shape of Android's
     * DeviceStorageMonitor default (sys_storage_threshold_percentage, _max_bytes, sys_storage_full_threshold_bytes).
     */
    fun storageLow(freeBytes: Long, totalBytes: Long): Boolean {
        if (totalBytes <= 0L) return false
        return freeBytes < (totalBytes / 10).coerceIn(50 * MB, 500 * MB)
    }

    /** The first reason to pause, or null when the index may work. Playback comes first: it is the cheapest to see. */
    fun pauseReason(c: IndexConditions): IndexPause? = when {
        c.playing -> IndexPause.Playback
        c.thermalHot -> IndexPause.Thermal
        c.batterySaver -> IndexPause.BatterySaver
        c.batteryLow -> IndexPause.BatteryLow
        c.storageLow -> IndexPause.StorageLow
        else -> null
    }
}

/** The platform half of [RcloneIndexGate]: thermal state, battery saver, battery and storage. */
internal expect object RcloneIndexEnvironment {
    fun read(): IndexConditions
}

/** Where the index asks "may I work now?". [read] is a seam for the tests. */
internal object RcloneIndexGate {
    internal var read: () -> IndexConditions = {
        RcloneIndexEnvironment.read().copy(playing = PlaybackActivity.isActive)
    }

    fun pauseReason(): IndexPause? = IndexGateLogic.pauseReason(read())

    /** How often a held index looks again. */
    const val RECHECK_MS = 30_000L
}

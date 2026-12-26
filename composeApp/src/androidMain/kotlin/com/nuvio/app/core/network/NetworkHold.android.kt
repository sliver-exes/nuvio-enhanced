package com.nuvio.app.core.network

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.logging.InAppLogger

actual object NetworkHold {
    private const val LOCK_TAG = "nuvio:network"
    private val counter = NetworkHoldCounter()
    private var appContext: Context? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    actual fun acquire(tag: String) {
        if (counter.acquire(tag)) lockAll(tag)
    }

    @Synchronized
    actual fun release(tag: String) {
        if (counter.release(tag)) unlockAll(tag)
    }

    // FULL_LOW_LATENCY (API 29) keeps Wi-Fi out of power save, but the platform only honours it
    // while the app is in the foreground with the screen on; FULL_HIGH_PERF is the earlier mode.
    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun lockAll(tag: String) {
        val context = appContext ?: return
        runCatching {
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = wakeLock ?: power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, LOCK_TAG)
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            lock.acquire()
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifi != null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val wl = wifiLock ?: wifi.createWifiLock(mode, LOCK_TAG)
                    .apply { setReferenceCounted(false) }
                    .also { wifiLock = it }
                wl.acquire()
            }
            InAppLogger.info("Network/Hold", "acquired by $tag")
        }.onFailure { InAppLogger.warn("Network/Hold", "acquire failed: ${it.message}") }
    }

    private fun unlockAll(tag: String) {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        InAppLogger.info("Network/Hold", "released by $tag")
    }
}

actual object NetworkPowerSettings {
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual val supported: Boolean = true

    actual val canRequestBatteryExemption: Boolean
        get() = AppFeaturePolicy.batteryExemptionRequestEnabled

    actual fun isBatteryExempt(): Boolean {
        val context = appContext ?: return false
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    actual fun openBatteryExemption() {
        val context = appContext ?: return
        val request = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        start(context, if (canRequestBatteryExemption) request else list, fallback = list)
    }

    actual fun dataSaverState(): DataSaverState {
        val manager = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return DataSaverState.Unsupported
        return when (manager.restrictBackgroundStatus) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> DataSaverState.On
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> DataSaverState.Exempt
            else -> DataSaverState.Off
        }
    }

    actual fun openDataSaverSettings() {
        val context = appContext ?: return
        val own = Intent(
            Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
        start(context, own, fallback = Intent(Settings.ACTION_DATA_USAGE_SETTINGS))
    }

    private fun start(context: Context, intent: Intent, fallback: Intent) {
        val ok = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!ok) runCatching { context.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

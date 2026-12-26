package com.nuvio.app.core.network

actual object NetworkHold {
    actual fun acquire(tag: String) {}
    actual fun release(tag: String) {}
}

actual object NetworkPowerSettings {
    actual val supported: Boolean = false
    actual val canRequestBatteryExemption: Boolean = false
    actual fun isBatteryExempt(): Boolean = true
    actual fun openBatteryExemption() {}
    actual fun dataSaverState(): DataSaverState = DataSaverState.Unsupported
    actual fun openDataSaverSettings() {}
}

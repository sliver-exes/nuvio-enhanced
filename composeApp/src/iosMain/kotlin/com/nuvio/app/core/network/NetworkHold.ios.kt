package com.nuvio.app.core.network

// iOS has no wake or Wi-Fi locks. Playback stays alive through the audio session category
// .playback with the "audio" background mode (iosApp/iosApp/Player/PlayerAudioSessionController.swift,
// Info.plist UIBackgroundModes) and the idle timer is disabled while playing (PlayerPlatformEffects.ios.kt).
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

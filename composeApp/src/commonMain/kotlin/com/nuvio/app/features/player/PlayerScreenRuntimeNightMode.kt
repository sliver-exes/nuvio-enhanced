package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

@Composable
internal fun PlayerScreenRuntime.BindNightModeEffects() {
    val nightMode = playerSettingsUiState.effectiveNightMode
    LaunchedEffect(playerController, nightMode) {
        playerController?.setNightMode(nightMode)
    }
}

internal fun PlayerScreenRuntime.setNightMode(mode: NightMode) {
    if (mode == NightMode.OFF) {
        PlayerSettingsRepository.setNightModeEnabled(false)
    } else {
        PlayerSettingsRepository.setNightMode(mode)
        PlayerSettingsRepository.setNightModeEnabled(true)
    }
}

@Composable
internal fun PlayerScreenRuntime.BindHdrEffects() {
    val hdrEnabled = playerSettingsUiState.hdrEnabled
    LaunchedEffect(playerController, hdrEnabled) {
        playerController?.setHdrEnabled(hdrEnabled)
    }
}

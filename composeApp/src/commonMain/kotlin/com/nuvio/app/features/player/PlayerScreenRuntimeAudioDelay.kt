package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Restores the audio delay saved for the output media plays on, when the player remembers it per
 * device, and keeps the engine on the current delay. Without that setting the delay lasts until
 * the player closes. A stream's own `audioDelayMs` hint only fills in when the user has no delay.
 */
@Composable
internal fun PlayerScreenRuntime.BindAudioDelayEffects() {
    val outputKey = rememberAudioOutputKey(enabled = playerSettingsUiState.rememberAudioDelayPerDevice)

    val streamHintMs = activeStream?.behaviorHints?.audioDelayMs

    LaunchedEffect(outputKey, streamHintMs) {
        audioOutputKey = outputKey
        audioDelayMs = resolveAudioDelayMs(
            saved = outputKey?.let { PlayerTrackPreferenceStorage.loadAudioDelayMs(it) },
            streamHint = streamHintMs,
            current = audioDelayMs,
            userSet = audioDelayUserSet && outputKey == null,
        )
    }

    LaunchedEffect(playerController, audioDelayMs) {
        playerController?.setAudioDelayMs(audioDelayMs)
    }
}

internal fun PlayerScreenRuntime.setAudioDelay(delayMs: Int) {
    val clamped = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    audioDelayMs = clamped
    audioDelayUserSet = true
    audioOutputKey?.let { PlayerTrackPreferenceStorage.saveAudioDelayMs(it, clamped) }
    playerController?.setAudioDelayMs(clamped)
}

/** Saved per-device delay first, then what the user set this session, then the stream's hint. */
internal fun resolveAudioDelayMs(saved: Int?, streamHint: Int?, current: Int, userSet: Boolean): Int = when {
    saved != null -> saved
    userSet -> current
    else -> (streamHint ?: 0).coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
}

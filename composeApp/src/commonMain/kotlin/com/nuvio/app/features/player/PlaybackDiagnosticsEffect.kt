package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.core.memory.PlaybackDiagnostics
import com.nuvio.app.core.memory.PlaybackShaderGuard
import kotlinx.coroutines.delay

private const val MEMORY_SAMPLE_INTERVAL_MS = 30_000L

/**
 * Feeds [PlaybackDiagnostics] while the player screen is up: starts the alive record, keeps its
 * facts current, samples memory every 30 s and clears the record on a clean exit or when the app
 * goes to the background.
 */
@Composable
internal fun PlaybackDiagnosticsEffect(
    titleId: String,
    engine: String,
    videoWidth: Int,
    videoHeight: Int,
    enhance: VideoEnhanceMode,
    animeSummary: String,
) {
    val latestEngine by rememberUpdatedState(engine)
    DisposableEffect(titleId) {
        PlaybackDiagnostics.begin(titleId, latestEngine)
        onDispose { PlaybackDiagnostics.end() }
    }
    val shaderSteps by PlaybackShaderGuard.steps.collectAsState()
    LaunchedEffect(engine, videoWidth, videoHeight, enhance, animeSummary, shaderSteps) {
        PlaybackDiagnostics.update(engine, videoWidth, videoHeight, enhance, "$animeSummary shed=$shaderSteps")
    }
    LaunchedEffect(titleId) {
        while (true) {
            delay(MEMORY_SAMPLE_INTERVAL_MS)
            PlaybackDiagnostics.sample()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> PlaybackDiagnostics.onBackground()
                Lifecycle.Event.ON_START -> PlaybackDiagnostics.onForeground()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

/** The anime enhancement settings as they go into the alive record. */
internal fun PlayerSettingsUiState.animeSummary(): String =
    "preset=$animePresetIndex upscale=$androidAnimeUpscaleEnabled sharpen=$androidAnimeLineSharpenEnabled allMedia=$animeAllMedia"

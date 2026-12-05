package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Downloads run at full speed while something plays and only yield when the stream needs the
 * bandwidth: they pause once the player is buffering or has under [PAUSE_BELOW_MS] buffered
 * ahead, and resume past [RESUME_ABOVE_MS] (the gap stops it flapping) or when playback stops.
 */
internal object StreamingPriority {
    const val PAUSE_BELOW_MS = 15_000L
    const val RESUME_ABOVE_MS = 30_000L

    private val _yielding = MutableStateFlow(false)
    val yielding: StateFlow<Boolean> = _yielding

    fun nextYielding(current: Boolean, isLoading: Boolean, bufferedAheadMs: Long): Boolean = when {
        isLoading || bufferedAheadMs < PAUSE_BELOW_MS -> true
        bufferedAheadMs > RESUME_ABOVE_MS -> false
        else -> current
    }

    fun onPlayback(isLoading: Boolean, positionMs: Long, bufferedPositionMs: Long) {
        _yielding.value = nextYielding(_yielding.value, isLoading, bufferedPositionMs - positionMs)
    }

    fun onPlaybackStopped() {
        _yielding.value = false
    }

    suspend fun awaitClear() {
        if (_yielding.value) _yielding.first { !it }
    }
}

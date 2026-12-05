package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Downloads run at full speed while something plays and only yield when the stream needs the
 * bandwidth: they pause once the player is buffering or has under [PAUSE_BELOW_MS] buffered
 * ahead, and resume past [RESUME_ABOVE_MS] (the gap stops it flapping) or when playback stops.
 * The download being played itself never yields: it is what the player is waiting on.
 */
internal object StreamingPriority {
    const val PAUSE_BELOW_MS = 15_000L
    const val RESUME_ABOVE_MS = 30_000L
    private const val WATCH_GRACE_MS = 30 * 60_000L

    private val _yielding = MutableStateFlow(false)
    val yielding: StateFlow<Boolean> = _yielding

    private val watched = MutableStateFlow<String?>(null)

    /** Marks the download whose partial file or stream the player is reading. */
    fun watch(downloadId: String) {
        watched.value = downloadId
    }

    fun shouldYield(downloadId: String): Boolean = _yielding.value && watched.value != downloadId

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
        watched.value = null
    }

    suspend fun awaitClear(downloadId: String) {
        if (shouldYield(downloadId)) {
            combine(_yielding, watched) { yield, id -> yield && id != downloadId }.first { !it }
        }
    }

    /** Holds a finished torrent's stream open while the player still reads it, for [WATCH_GRACE_MS] at most. */
    suspend fun awaitUnwatched(downloadId: String) {
        if (watched.value == downloadId) withTimeoutOrNull(WATCH_GRACE_MS) { watched.first { it != downloadId } }
    }
}

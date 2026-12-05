package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tracks the download whose partial file or stream the player reads. Downloads are never paused
 * or rate-limited for playback; this only keeps a finished torrent's stream open while watched.
 */
internal object StreamingPriority {
    private const val WATCH_GRACE_MS = 30 * 60_000L

    private val watched = MutableStateFlow<String?>(null)

    /** Marks the download whose partial file or stream the player is reading. */
    fun watch(downloadId: String) {
        watched.value = downloadId
    }

    fun onPlaybackStopped() {
        watched.value = null
    }

    /** Holds a finished torrent's stream open while the player still reads it, for [WATCH_GRACE_MS] at most. */
    suspend fun awaitUnwatched(downloadId: String) {
        if (watched.value == downloadId) withTimeoutOrNull(WATCH_GRACE_MS) { watched.first { it != downloadId } }
    }
}

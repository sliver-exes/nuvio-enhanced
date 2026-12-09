package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Tracks the download whose partial file the player reads. Downloads are never paused or
 * rate-limited for playback.
 */
internal object StreamingPriority {
    private val watched = MutableStateFlow<String?>(null)

    /** Marks the download whose partial file the player is reading. */
    fun watch(downloadId: String) {
        watched.value = downloadId
    }

    fun onPlaybackStopped() {
        watched.value = null
    }
}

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

    @kotlin.concurrent.Volatile
    private var sourceReadId: String? = null

    @kotlin.concurrent.Volatile
    private var sourceReadAtMs = 0L

    /** The player just read bytes of [downloadId] from its source (not from disk): its download should make room. */
    fun playerReadsSource(downloadId: String?) {
        sourceReadId = downloadId
        sourceReadAtMs = DownloadsClock.nowEpochMs()
    }

    /** True for [YIELD_WINDOW_MS] after the player last read [downloadId] from its source. */
    fun downloadShouldYield(downloadId: String): Boolean =
        sourceReadId == downloadId && DownloadsClock.nowEpochMs() - sourceReadAtMs < YIELD_WINDOW_MS

    /** How long each connection of the download waits after a chunk while the player is being served from the source. */
    const val YIELD_PAUSE_MS = 25L
    private const val YIELD_WINDOW_MS = 2_000L
}

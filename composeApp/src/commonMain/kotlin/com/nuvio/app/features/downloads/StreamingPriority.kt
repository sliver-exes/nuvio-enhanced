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

/**
 * The player-first pause of one download connection when the transfer cannot sleep between reads itself (iOS: NSURLSession
 * hands the data over in chunks of any size). For every [CHUNK_BYTES] received while the player is being served from the
 * source it asks for [StreamingPriority.YIELD_PAUSE_MS] of waiting, the same 25 ms per 64 KB the Android segments use. // fork:follow452
 */
internal class YieldPacer(private val shouldYield: () -> Boolean) {
    private var sinceLastPause = 0L

    /** How long the connection waits after receiving [bytes]; 0 when it goes on at once. */
    fun pauseAfter(bytes: Int): Long {
        sinceLastPause += bytes
        val blocks = sinceLastPause / CHUNK_BYTES
        if (blocks == 0L) return 0L
        sinceLastPause -= blocks * CHUNK_BYTES // a big delivery owes one pause per 64 KB, a small one waits for the rest
        return if (shouldYield()) StreamingPriority.YIELD_PAUSE_MS * blocks else 0L
    }

    companion object {
        const val CHUNK_BYTES = 64L * 1024L
    }
}

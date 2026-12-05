package com.nuvio.app.features.downloads

import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Downloads run at full speed while something plays. When the stream needs the bandwidth (the
 * player is buffering or has under [CONSTRAIN_BELOW_MS] buffered ahead) every other download is
 * capped at [CONSTRAINED_BYTES_PER_SECOND]; the cap lifts past [RELEASE_ABOVE_MS] (the gap stops
 * it flapping), when playback stops, or when the player stops reporting for [STALE_MS].
 * Downloads never pause. The download being played itself is never capped: the player waits on it.
 */
internal object StreamingPriority {
    const val CONSTRAIN_BELOW_MS = 15_000L
    const val RELEASE_ABOVE_MS = 30_000L
    const val CONSTRAINED_BYTES_PER_SECOND = 1024L * 1024L
    const val STALE_MS = 5_000L
    private const val WATCH_GRACE_MS = 30 * 60_000L

    private val origin = TimeSource.Monotonic.markNow()
    internal var clockMs: () -> Long = { origin.elapsedNow().inWholeMilliseconds }

    private val _constrained = MutableStateFlow(false)
    val constrained: StateFlow<Boolean> = _constrained
    private var lastUpdateMs = 0L

    private val watched = MutableStateFlow<String?>(null)

    /** Marks the download whose partial file or stream the player is reading. */
    fun watch(downloadId: String) {
        watched.value = downloadId
    }

    /** True while the player needs the bandwidth and no fresh report has gone stale. */
    fun isConstrained(): Boolean = _constrained.value && clockMs() - lastUpdateMs < STALE_MS

    fun shouldThrottle(downloadId: String): Boolean = isConstrained() && watched.value != downloadId

    fun nextConstrained(current: Boolean, isLoading: Boolean, bufferedAheadMs: Long): Boolean = when {
        isLoading || bufferedAheadMs < CONSTRAIN_BELOW_MS -> true
        bufferedAheadMs > RELEASE_ABOVE_MS -> false
        else -> current
    }

    /** Milliseconds to wait so [bytes] read over [elapsedMs] stay within [bytesPerSecond]. */
    fun throttleDelayMs(bytes: Long, elapsedMs: Long, bytesPerSecond: Long = CONSTRAINED_BYTES_PER_SECOND): Long =
        (bytes * 1000L / bytesPerSecond - elapsedMs).coerceAtLeast(0L)

    fun onPlayback(isLoading: Boolean, positionMs: Long, bufferedPositionMs: Long) {
        lastUpdateMs = clockMs()
        _constrained.value = nextConstrained(_constrained.value, isLoading, bufferedPositionMs - positionMs)
    }

    fun onPlaybackStopped() {
        _constrained.value = false
        watched.value = null
    }

    /** Holds a finished torrent's stream open while the player still reads it, for [WATCH_GRACE_MS] at most. */
    suspend fun awaitUnwatched(downloadId: String) {
        if (watched.value == downloadId) withTimeoutOrNull(WATCH_GRACE_MS) { watched.first { it != downloadId } }
    }
}

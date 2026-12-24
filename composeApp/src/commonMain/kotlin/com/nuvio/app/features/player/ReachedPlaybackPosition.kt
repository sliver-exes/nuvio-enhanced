package com.nuvio.app.features.player

import kotlin.math.abs

/**
 * Remembers the last position that really played, apart from the position a seek asked for.
 *
 * Engines report the requested target as soon as a seek is issued, and libmpv with keep-open
 * jumps to the end of the file when a seek finds no data. If the stream then dies, the reported
 * position (the target or the duration) overstates what was watched. A seek counts as reached only
 * once playback has moved on from the target; until then [reachedMs] stays at the last position
 * that played before the seek.
 */
internal class ReachedPlaybackPosition {
    var reachedMs: Long = 0L
        private set
    private var seekTargetMs: Long? = null

    /** A new source or engine instance starts at [startPositionMs]. */
    fun onLoad(startPositionMs: Long = 0L) {
        reachedMs = startPositionMs.coerceAtLeast(0L)
        seekTargetMs = null
    }

    fun onSeek(targetMs: Long) {
        seekTargetMs = targetMs.coerceAtLeast(0L)
    }

    /** Feeds an engine snapshot. Only frames that are playing count as played. */
    fun onSnapshot(positionMs: Long, isPlaying: Boolean, isLoading: Boolean, isEnded: Boolean) {
        if (isEnded || isLoading || !isPlaying) return
        val target = seekTargetMs
        if (target == null) {
            reachedMs = positionMs.coerceAtLeast(0L)
            return
        }
        val advancedPastTarget = positionMs - target
        if (advancedPastTarget in SeekReachedMinAdvanceMs..SeekReachedMaxAdvanceMs) {
            seekTargetMs = null
            reachedMs = positionMs.coerceAtLeast(0L)
        } else if (abs(positionMs - target) > SeekReachedMaxAdvanceMs) {
            // Still playing the part from before the seek (the seek has not landed yet).
            reachedMs = positionMs.coerceAtLeast(0L)
        }
    }

    /**
     * The position to keep when playback ends. When a seek never reached playing and its target
     * is more than [farFromEndMs] before the end, the end is not a real one and the last played
     * position is returned; otherwise [reportedMs].
     */
    fun positionForEnd(reportedMs: Long, durationMs: Long, farFromEndMs: Long): Long {
        val target = seekTargetMs ?: return reportedMs
        if (durationMs <= 0L || durationMs - target <= farFromEndMs) return reportedMs
        return reachedMs
    }

    private companion object {
        const val SeekReachedMinAdvanceMs = 1_000L
        const val SeekReachedMaxAdvanceMs = 30_000L
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class ReachedPlaybackPositionTest {
    private val hour = 3_600_000L
    private val duration = 2 * hour

    private fun ReachedPlaybackPosition.play(positionMs: Long) =
        onSnapshot(positionMs = positionMs, isPlaying = true, isLoading = false, isEnded = false)

    @Test
    fun followsPlaybackWithoutASeek() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.play(5_000L)
        reached.play(65_000L)

        assertEquals(65_000L, reached.reachedMs)
        assertEquals(65_000L, reached.positionForEnd(reportedMs = 65_000L, durationMs = duration, farFromEndMs = 60_000L))
    }

    @Test
    fun seekThatNeverPlayedKeepsThePositionBeforeIt() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.play(120_000L)
        reached.onSeek(hour)
        // The engine reports the target, then the stream ends at once.
        reached.onSnapshot(positionMs = hour, isPlaying = false, isLoading = true, isEnded = false)

        assertEquals(120_000L, reached.reachedMs)
        assertEquals(
            120_000L,
            reached.positionForEnd(reportedMs = hour, durationMs = duration, farFromEndMs = 60_000L),
        )
    }

    @Test
    fun seekCountsAsReachedOnceItPlaysPastTheTarget() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.play(120_000L)
        reached.onSeek(hour)
        reached.play(hour + 2_000L)

        assertEquals(hour + 2_000L, reached.reachedMs)
        assertEquals(
            hour + 5_000L,
            reached.positionForEnd(reportedMs = hour + 5_000L, durationMs = duration, farFromEndMs = 60_000L),
        )
    }

    @Test
    fun seekNearTheEndIsATrueEnd() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.play(120_000L)
        reached.onSeek(duration - 20_000L)

        assertEquals(
            duration,
            reached.positionForEnd(reportedMs = duration, durationMs = duration, farFromEndMs = 60_000L),
        )
    }

    @Test
    fun playingTheOldPositionWhileASeekIsInFlightStillCounts() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.play(120_000L)
        reached.onSeek(hour)
        reached.play(122_000L)

        assertEquals(122_000L, reached.reachedMs)
    }

    @Test
    fun loadResetsTheTracker() {
        val reached = ReachedPlaybackPosition()
        reached.play(500_000L)
        reached.onSeek(hour)
        reached.onLoad(0L)

        assertEquals(0L, reached.reachedMs)
        assertEquals(30_000L, reached.positionForEnd(reportedMs = 30_000L, durationMs = duration, farFromEndMs = 60_000L))
    }

    @Test
    fun resumeSeekCountsAsReachedEvenIfTheFileStartsPlayingFirst() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.onResumeSeek(hour)
        reached.play(3_000L)

        assertEquals(hour, reached.reachedMs)
        assertEquals(
            hour,
            reached.positionForEnd(reportedMs = duration, durationMs = duration, farFromEndMs = 60_000L),
        )
    }

    @Test
    fun resumeSeekThatLandsTracksPlaybackNormally() {
        val reached = ReachedPlaybackPosition()
        reached.onLoad(0L)
        reached.onResumeSeek(hour)
        reached.play(hour + 2_000L)
        reached.play(hour + 10_000L)

        assertEquals(hour + 10_000L, reached.reachedMs)
    }
}

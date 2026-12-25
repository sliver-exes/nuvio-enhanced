package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerNextEpisodeRulesTest {
    private fun outro(startSec: Double, endSec: Double) =
        SkipInterval(startTime = startSec, endTime = endSec, type = "outro", provider = "introdb")

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByAnExplicitScene() {
        val intervals = listOf(
            outro(startSec = 2_400.0, endSec = 2_520.0),
            SkipInterval(startTime = 2_525.0, endTime = 2_580.0, type = "post-credits", provider = "introdb"),
        )
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByALongTail() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_520.0))
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWhenTheOutroEndsAtTheFileEnd() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_598.0))
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWithoutCreditsIntervals() {
        val intervals = listOf(
            SkipInterval(startTime = 60.0, endTime = 150.0, type = "intro", provider = "introdb"),
        )
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }
    private val outroAfterFileEnd = listOf(outro(startSec = 2_506.0, endSec = 2_531.0))

    private fun shouldShowWithOutro(
        positionMs: Long,
        durationMs: Long,
        mode: NextEpisodeThresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
    ) = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
        positionMs = positionMs,
        durationMs = durationMs,
        skipIntervals = outroAfterFileEnd,
        thresholdMode = mode,
        thresholdPercent = 99f,
        thresholdMinutesBeforeEnd = 1f,
    )

    @Test
    fun anOutroStartingAfterTheEndOfTheFileFallsBackToThePercentageThreshold() {
        val mode = NextEpisodeThresholdMode.PERCENTAGE
        assertFalse(shouldShowWithOutro(positionMs = 2_403_000L, durationMs = 2_428_000L, mode = mode))
        assertTrue(shouldShowWithOutro(positionMs = 2_404_000L, durationMs = 2_428_000L, mode = mode))
    }

    @Test
    fun anOutroStartingAfterTheEndOfTheFileFallsBackToTheMinutesThreshold() {
        assertFalse(shouldShowWithOutro(positionMs = 2_367_000L, durationMs = 2_428_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_368_000L, durationMs = 2_428_000L))
    }

    @Test
    fun anOutroEndingNearTheFileEndStillFiresAtTheOutroStart() {
        assertFalse(shouldShowWithOutro(positionMs = 2_505_000L, durationMs = 2_533_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_506_000L, durationMs = 2_533_000L))
    }

    @Test
    fun aShortHeuristicTailAfterAnOutroStillShowsTheCardAtTheTrigger() {
        // Upstream holds the card back for a short heuristic tail; we show it at the user's trigger
        // point (0fcf4c4bf, see NextEpisodeCountdownTest), so the tail never delays the next episode.
        assertFalse(shouldShowWithOutro(positionMs = 2_489_000L, durationMs = 2_550_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_490_000L, durationMs = 2_550_000L))
        assertTrue(shouldShowWithOutro(positionMs = 2_540_000L, durationMs = 2_550_000L))
    }

    // 2026-06-01T12:00:00Z
    private val now = 1_780_315_200_000L

    @Test
    fun anEpisodeWithAPastDateHasAired() {
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("2026-05-31", now))
    }

    @Test
    fun anEpisodeWithAFutureDateHasNotAired() {
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired("2026-06-02", now))
    }

    @Test
    fun aZonedTimestampUsesTheExactReleaseTime() {
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("2026-06-01T11:59:59Z", now))
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired("2026-06-01T20:00:00Z", now))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("2026-06-01T20:00:00+09:00", now))
    }

    @Test
    fun blankOrUnparseableReleaseCountsAsAired() {
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired(null, now))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("  ", now))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired("soon", now))
    }
}

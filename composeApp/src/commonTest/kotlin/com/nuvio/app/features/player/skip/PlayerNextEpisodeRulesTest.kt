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

    private val shortTailOutro = outro(startSec = 2_524.0, endSec = 2_563.0)

    private fun cardAt(
        positionMs: Long,
        mode: NextEpisodeThresholdMode,
        skipIntervals: List<SkipInterval> = listOf(shortTailOutro),
    ) = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
        positionMs = positionMs,
        durationMs = 2_574_000L,
        skipIntervals = skipIntervals,
        thresholdMode = mode,
        thresholdPercent = 99f,
        thresholdMinutesBeforeEnd = 1f,
    )

    // 1.1.0 (b6bd7bf02) held the card back until the outro ended; the fork shows it at the user's trigger point instead
    // (fork:player:heuristic-tail), so a short preview after the ending does not delay it.
    @Test
    fun aShortHeuristicTailShowsTheCardAtTheUsersTrigger() {
        val triggerMs = mapOf(
            NextEpisodeThresholdMode.PERCENTAGE to 2_548_260L, // 99 % of 2_574_000
            NextEpisodeThresholdMode.MINUTES_BEFORE_END to 2_514_000L, // 1 minute before the end
        )
        for (mode in NextEpisodeThresholdMode.entries) {
            val trigger = triggerMs.getValue(mode)
            assertFalse(cardAt(trigger - 1_000L, mode))
            assertTrue(cardAt(trigger + 1_000L, mode))
            assertTrue(cardAt(2_574_000L, mode))
        }
    }

    @Test
    fun aLongHeuristicTailShowsTheCardAtTheThreshold() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_420.0))
        val mode = NextEpisodeThresholdMode.MINUTES_BEFORE_END
        assertFalse(cardAt(2_513_999L, mode, intervals))
        assertTrue(cardAt(2_514_000L, mode, intervals))
    }

    @Test
    fun anExplicitPostCreditsSceneStillHoldsTheCardUntilTheSceneEnds() {
        val scene = SkipInterval(startTime = 2_563.0, endTime = 2_571.0, type = "post-credits", provider = "introdb")
        for (mode in NextEpisodeThresholdMode.entries) {
            assertFalse(cardAt(2_570_999L, mode, listOf(shortTailOutro, scene)))
            assertTrue(cardAt(2_571_000L, mode, listOf(shortTailOutro, scene)))
        }
    }

    // fork:player:release-time. 2026-06-01T12:00:00Z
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

    @Test
    fun movieRecommendationStagesFollowTheEnding() {
        assertEquals(0, PlayerNextEpisodeRules.movieRecommendationStage(0, 7_200_000L, false))
        assertEquals(1, PlayerNextEpisodeRules.movieRecommendationStage(7_000_000L, 7_200_000L, false))
        assertEquals(2, PlayerNextEpisodeRules.movieRecommendationStage(7_180_000L, 7_200_000L, false))
        assertEquals(3, PlayerNextEpisodeRules.movieRecommendationStage(0, 0, true))
        assertTrue(PlayerNextEpisodeRules.movieRecommendationShown(2, 1))
        assertFalse(PlayerNextEpisodeRules.movieRecommendationShown(1, 1))
    }
}

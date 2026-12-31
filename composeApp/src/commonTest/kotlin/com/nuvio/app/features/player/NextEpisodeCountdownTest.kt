package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.skip.NextEpisodeThresholdMode
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SkipInterval
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NextEpisodeCountdownTest {

    private val duration = 45 * 60_000L

    private fun showCard(positionMs: Long, intervals: List<SkipInterval> = emptyList()) =
        PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
            positionMs = positionMs,
            durationMs = duration,
            skipIntervals = intervals,
            thresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            thresholdPercent = 99f,
            thresholdMinutesBeforeEnd = DEFAULT_NEXT_EPISODE_TAIL_MINUTES,
        )

    @Test
    fun countdownStartsAtConfiguredSeconds() {
        assertEquals(10, nextEpisodeCountdownStartSeconds(DEFAULT_NEXT_EPISODE_COUNTDOWN_SECONDS, 0L))
        assertEquals(20, nextEpisodeCountdownStartSeconds(20, 0L))
    }

    @Test
    fun sourceSearchTimeCountsAgainstTheCountdown() {
        assertEquals(6, nextEpisodeCountdownStartSeconds(10, 4_300L))
        assertEquals(1, nextEpisodeCountdownStartSeconds(10, 30_000L))
    }

    @Test
    fun countdownIsClampedToTheAllowedRange() {
        assertEquals(MIN_NEXT_EPISODE_COUNTDOWN_SECONDS, nextEpisodeCountdownStartSeconds(1, 0L))
        assertEquals(MAX_NEXT_EPISODE_COUNTDOWN_SECONDS, nextEpisodeCountdownStartSeconds(500, 0L))
    }

    @Test
    fun withoutOutroDataCardShowsInLast30Seconds() {
        assertFalse(showCard(duration - 31_000L))
        assertTrue(showCard(duration - 30_000L))
        assertTrue(showCard(duration - 5_000L))
    }

    @Test
    fun withOutroDataCardShowsWhenCreditsStart() {
        val outro = SkipInterval(startTime = 2_580.0, endTime = 2_699.0, type = "outro", provider = "introdb")
        assertFalse(showCard(2_570_000L, listOf(outro)))
        assertTrue(showCard(2_580_000L, listOf(outro)))
    }

    @Test
    fun noNextEpisodeForTheLastEpisodeOrMovies() {
        val episodes = listOf(
            MetaVideo(id = "s1e1", title = "One", season = 1, episode = 1),
            MetaVideo(id = "s1e2", title = "Two", season = 1, episode = 2),
        )
        assertEquals("s1e2", PlayerNextEpisodeRules.resolveNextEpisode(episodes, 1, 1)?.id)
        assertNull(PlayerNextEpisodeRules.resolveNextEpisode(episodes, 1, 2))
        assertNull(PlayerNextEpisodeRules.resolveNextEpisode(emptyList(), null, null))
    }

    @Test
    fun videoShrinksOnlyWhileTheCardIsUp() {
        fun shrink(
            cardVisible: Boolean = true,
            hasNext: Boolean = true,
            ended: Boolean = false,
            stillWatching: Boolean = false,
            locked: Boolean = false,
            folded: Boolean = false,
        ) = shouldShrinkVideoForNextEpisode(cardVisible, hasNext, ended, stillWatching, locked, folded)

        assertTrue(shrink())
        assertFalse(shrink(cardVisible = false))
        assertFalse(shrink(hasNext = false))
        assertFalse(shrink(ended = true))
        assertFalse(shrink(stillWatching = true))
        assertFalse(shrink(locked = true))
        assertFalse(shrink(folded = true))
    }

    @Test
    fun animeEndingFollowedByShortPreviewStillShowsTheCard() {
        // ED ends 20 s before the file does, the rest is the next-episode preview.
        val ending = SkipInterval(startTime = 42 * 60.0 + 30.0, endTime = 44 * 60.0 + 40.0, type = "ed", provider = "aniskip")
        val triggerMs = duration - 30_000L
        // The fork showed the card at the trigger point; upstream (b6bd7bf02) waits for the tail to start, 10 s later here.
        assertEquals(false, showCard(triggerMs - 1_000L, listOf(ending)))
        assertEquals(false, showCard(triggerMs, listOf(ending)))
        assertEquals(true, showCard(duration - 20_000L, listOf(ending)))
        assertEquals(true, showCard(duration - 1_000L, listOf(ending)))
    }
}

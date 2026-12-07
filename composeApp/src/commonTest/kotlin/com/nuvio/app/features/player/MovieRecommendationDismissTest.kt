package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MovieRecommendationDismissTest {
    private val ended = PlayerNextEpisodeRules.MOVIE_RECOMMENDATION_STAGE_ENDED

    @Test
    fun dismissAtEndStaysDismissedOnLaterTicks() {
        val dismissed = PlayerNextEpisodeRules.movieRecommendationStage(100_000L, 100_000L, isEnded = true)
        assertEquals(ended, dismissed)
        repeat(3) {
            val stage = PlayerNextEpisodeRules.movieRecommendationStage(100_000L, 100_000L, isEnded = true)
            assertFalse(PlayerNextEpisodeRules.movieRecommendationShown(stage, dismissed))
        }
    }

    @Test
    fun earlierDismissReturnsAtLaterStage() {
        assertFalse(PlayerNextEpisodeRules.movieRecommendationShown(stage = 1, dismissedStage = 1))
        assertTrue(PlayerNextEpisodeRules.movieRecommendationShown(stage = 2, dismissedStage = 1))
        assertTrue(PlayerNextEpisodeRules.movieRecommendationShown(stage = ended, dismissedStage = 2))
    }
}

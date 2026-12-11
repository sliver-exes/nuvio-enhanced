package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SkipButtonTimingTest {
    private val intro = SkipInterval(startTime = 90.0, endTime = 180.0, type = "intro", provider = "introdb")

    @Test
    fun buttonShowsFromTheFirstMillisecondOfTheSegment() {
        assertFalse(intro.isSkipButtonWindow(89_999L, offsetSeconds = 0))
        assertTrue(intro.isSkipButtonWindow(90_000L, offsetSeconds = 0))
    }

    @Test
    fun buttonGoesAwayOneSecondBeforeTheSegmentEnds() {
        assertTrue(intro.isSkipButtonWindow(178_999L, offsetSeconds = 0))
        assertFalse(intro.isSkipButtonWindow(179_000L, offsetSeconds = 0))
        assertFalse(intro.isSkipButtonWindow(179_900L, offsetSeconds = 0))
    }

    @Test
    fun introOffsetDelaysTheShowEdgeOnlyForIntroLikeSegments() {
        assertFalse(intro.isSkipButtonWindow(92_999L, offsetSeconds = 3))
        assertTrue(intro.isSkipButtonWindow(93_000L, offsetSeconds = 3))
        val recap = intro.copy(type = "recap")
        assertTrue(recap.isSkipButtonWindow(90_000L, offsetSeconds = 3))
    }

    @Test
    fun segmentShorterThanTheGuardNeverShows() {
        val blip = SkipInterval(10.0, 10.8, "intro", "introdb")
        assertFalse(blip.isSkipButtonWindow(10_000L, offsetSeconds = 0))
    }

    @Test
    fun openEndedSegmentStaysVisibleToTheEnd() {
        val open = SkipInterval(1_500.0, Double.MAX_VALUE, "ed", "animeskip")
        assertTrue(open.isSkipButtonWindow(1_500_000L, offsetSeconds = 0))
        assertTrue(open.isSkipButtonWindow(2_000_000L, offsetSeconds = 0))
    }

    @Test
    fun skipSeeksToTheSegmentEndNotPastIt() {
        assertEquals(180_000L, intro.internalSkipAction(listOf(intro), 1_400_000L)?.targetMs)
    }

    @Test
    fun skipTargetRoundsToTheNearestMillisecondInsteadOfTruncating() {
        // 1.001 * 1000.0 is 1000.9999999999999 in binary floating point; truncating would land 1 ms early.
        assertEquals(1_001L, secondsToMs(1.001))
        assertEquals(83_700L, secondsToMs(83.7))
        val odd = SkipInterval(0.0, 1.001, "intro", "introdb")
        assertEquals(1_001L, odd.internalSkipAction(listOf(odd), 1_400_000L)?.targetMs)
    }

    @Test
    fun skipTargetStopsAtTheFollowingPostCreditsScene() {
        val outro = SkipInterval(1_300.0, 1_380.0, "outro", "introdb")
        val scene = SkipInterval(1_390.0, 1_400.0, "post-credits", "introdb")
        val action = assertNotNull(outro.internalSkipAction(listOf(outro, scene), 1_400_000L))
        assertEquals(1_390_000L, action.targetMs)
        assertTrue(action.skipsToPostCredits)
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSeekGateTest {
    private val open = PlayerPlaybackSnapshot(isLoading = false, isOpening = false, durationMs = 60_000L)

    @Test
    fun snapshotsAreSeekableUnlessAnEngineSaysOtherwise() {
        assertFalse(PlayerPlaybackSnapshot().seekBlocked)
        assertFalse(open.seekBlocked)
    }

    @Test
    fun anOpenSourceThatCannotSeekBlocksSeeking() {
        assertTrue(open.copy(seekable = false).seekBlocked)
    }

    @Test
    fun aSourceStillOpeningIsNeverBlocked() {
        // mpv reports seekable=false until the file has loaded.
        assertFalse(open.copy(seekable = false, isOpening = true).seekBlocked)
    }

    @Test
    fun seekingIsAllowedWithoutAHintWhenTheSourceSeeks() {
        assertEquals(SeekGateDecision(allowed = true, showHint = false), decideSeek(open, hintShown = false))
    }

    @Test
    fun blockedSeekShowsTheHintOnlyOncePerPlayback() {
        val blocked = open.copy(seekable = false)
        assertEquals(SeekGateDecision(allowed = false, showHint = true), decideSeek(blocked, hintShown = false))
        assertEquals(SeekGateDecision(allowed = false, showHint = false), decideSeek(blocked, hintShown = true))
    }
}

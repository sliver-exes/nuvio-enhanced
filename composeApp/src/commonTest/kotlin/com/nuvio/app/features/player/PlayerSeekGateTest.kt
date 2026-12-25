package com.nuvio.app.features.player

import com.nuvio.app.features.downloads.SeekCacheMode
import com.nuvio.app.features.downloads.SeekCacheView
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
        assertEquals(SeekGateDecision(allowed = false, showHint = true, refusal = SeekRefusal.Unavailable), decideSeek(blocked, hintShown = false))
        assertEquals(SeekGateDecision(allowed = false, showHint = false, refusal = SeekRefusal.Unavailable), decideSeek(blocked, hintShown = true))
    }

    private val full = SeekCacheView(SeekCacheMode.Full, complete = false, cachedFraction = 0.4f)

    @Test
    fun aFillingCacheAllowsSeeksIntoCachedDataAndHintsBeyondIt() {
        assertEquals(SeekGateDecision(allowed = true, showHint = false), decideSeek(open, false, full, targetMs = 20_000L))
        assertEquals(
            SeekGateDecision(allowed = false, showHint = true, refusal = SeekRefusal.NotCached),
            decideSeek(open, false, full, targetMs = 30_000L),
        )
        assertEquals(
            SeekGateDecision(allowed = false, showHint = false, refusal = SeekRefusal.NotCached),
            decideSeek(open, true, full, targetMs = 30_000L),
        )
    }

    @Test
    fun aSeekWithoutATargetIsNotJudgedAgainstTheCache() {
        assertTrue(decideSeek(open, false, full, targetMs = null).allowed)
    }

    @Test
    fun aCompleteCacheAllowsEverything() {
        assertTrue(decideSeek(open, false, full.copy(complete = true, cachedFraction = 1f), targetMs = 59_000L).allowed)
    }

    @Test
    fun aRollingWindowNeverRefusesASeek() {
        val window = SeekCacheView(SeekCacheMode.Window(300L * 1024 * 1024), complete = false, cachedFraction = 0.1f)
        assertTrue(decideSeek(open, false, window, targetMs = 50_000L).allowed)
    }

    @Test
    fun anEngineThatCannotSeekStaysBlockedWhileTheCacheFills() {
        val unseekable = open.copy(seekable = false)
        assertEquals(SeekRefusal.NotCached, decideSeek(unseekable, false, full, targetMs = 1_000L).refusal)
        assertEquals(SeekRefusal.Unavailable, decideSeek(unseekable, false, full.copy(complete = true), targetMs = 1_000L).refusal)
    }

    @Test
    fun theSeekBarDrawsTheCachedSpanTheGateJudgesAgainst() {
        val shown = open.showingSeekCache(full)
        assertEquals(0L, shown.bufferedStartMs)
        assertEquals(24_000L, shown.bufferedPositionMs)
        // The end of the drawn bar is exactly where the gate stops allowing seeks.
        assertTrue(decideSeek(open, false, full, targetMs = shown.bufferedPositionMs).allowed)
        assertFalse(decideSeek(open, false, full, targetMs = shown.bufferedPositionMs + 1L).allowed)
    }

    @Test
    fun aWindowIsDrawnFromItsLowEdge() {
        val window = SeekCacheView(SeekCacheMode.Window(300L * 1024 * 1024), complete = false, cachedFraction = 0.5f, lowFraction = 0.25f)
        val shown = open.showingSeekCache(window)
        assertEquals(15_000L, shown.bufferedStartMs)
        assertEquals(30_000L, shown.bufferedPositionMs)
    }

    @Test
    fun aCompleteCacheIsDrawnFull() {
        val shown = open.showingSeekCache(full.copy(complete = true, cachedFraction = 1f))
        assertEquals(0L, shown.bufferedStartMs)
        assertEquals(60_000L, shown.bufferedPositionMs)
    }

    @Test
    fun withoutACacheTheEngineBufferIsDrawn() {
        val engine = open.copy(bufferedPositionMs = 9_000L)
        assertEquals(engine, engine.showingSeekCache(null as SeekCacheView?))
        val unknownDuration = engine.copy(durationMs = 0L)
        assertEquals(unknownDuration, unknownDuration.showingSeekCache(full))
    }

    @Test
    fun theBufferedRangeIsClampedToTheTimeline() {
        assertEquals(PlayerBufferedRange(0.25f, 0.5f), playerBufferedRange(15_000L, 30_000L, 60_000L))
        assertEquals(PlayerBufferedRange(0f, 1f), playerBufferedRange(-5L, 90_000L, 60_000L))
        assertTrue(playerBufferedRange(0L, 10L, 0L).isEmpty)
    }

    @Test
    fun aLocalFileNeverHasASeekCacheSoNoSeekWaitsForOne() {
        assertEquals(null, seekCacheViewFor("content://com.android.externalstorage.documents/tree/a/document/b"))
        assertEquals(null, seekCacheViewFor("file:///data/user/0/app/files/downloads/a.mkv"))
        // With no cache the gate only asks the engine, and a seekable local file is always allowed, however far back.
        assertEquals(SeekGateDecision(allowed = true, showHint = false), decideSeek(open, false, seekCacheViewFor("content://x/y"), targetMs = 1L))
    }
}

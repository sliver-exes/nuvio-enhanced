package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

/** The slow lane in virtual time: one call at a time, no pacing of its own, a gate. */
@OptIn(ExperimentalCoroutinesApi::class)
class RcloneIndexLaneTest {
    @Test
    fun oneCallInFlightEvenWhenManyAreAsked() = runTest {
        val lane = IndexLane(now = { currentTime })
        val calls = (1..8).map { async { lane.slot { delay(120) } } }
        calls.awaitAll()
        assertEquals(1, lane.peakInFlight)
        assertEquals(8, lane.callCount)
    }

    @Test
    fun theLaneAddsNoPacingOfItsOwn() = runTest {
        assertEquals(0L, IndexLane.MIN_GAP_MS)
        assertEquals(0L, IndexLane.PAGE_GAP_MS)
        val lane = IndexLane(now = { currentTime })
        val starts = mutableListOf<Long>()
        (1..40).map { async { lane.slot { starts += currentTime; delay(30) } } }.awaitAll()
        assertEquals(40, starts.size)
        // Back to back: each call starts when the one before it ended, with no gap and no rest.
        for (i in 1 until starts.size) assertEquals(30L, starts[i] - starts[i - 1], "call $i started after a gap")
        assertEquals(1, lane.peakInFlight)
    }

    @Test
    fun aHeldGateStartsNothingUntilItOpens() = runTest {
        val openAt = 90_000L
        val lane = IndexLane(now = { currentTime }, gate = { if (currentTime < openAt) IndexPause.Thermal else null })
        var started = -1L
        lane.slot { started = currentTime }
        assertTrue(started >= openAt, "started at $started")
    }

    @Test
    fun noCallStartsInsideAPausedWindow() = runTest {
        // Paused 10 s..40 s (a hot phone) and 70 s..100 s (a video is playing).
        fun pausedAt(t: Long): IndexPause? = when {
            t in 10_000 until 40_000 -> IndexPause.Thermal
            t in 70_000 until 100_000 -> IndexPause.Playback
            else -> null
        }
        val lane = IndexLane(now = { currentTime }, gate = { pausedAt(currentTime) })
        val starts = mutableListOf<Long>()
        (1..300).map { async { lane.slot { starts += currentTime; delay(200) } } }.awaitAll()
        assertEquals(300, starts.size)
        for (t in starts) assertEquals(null, pausedAt(t), "a call started at $t, inside a pause")
        assertTrue(starts.any { it < 10_000 }, "work happens before the first pause")
        assertTrue(starts.any { it in 40_000 until 70_000 }, "work resumes between the pauses")
        assertTrue(starts.any { it >= 100_000 }, "work resumes after the last pause")
    }
}

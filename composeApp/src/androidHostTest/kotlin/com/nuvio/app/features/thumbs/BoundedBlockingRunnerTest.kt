package com.nuvio.app.features.thumbs

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A fling over a big folder starts a frame read per card and cancels it when the card leaves the screen. */
class BoundedBlockingRunnerTest {
    private class Gauge {
        val live = AtomicInteger()
        var peak = 0
        val started = AtomicInteger()
        @Synchronized fun enter() { started.incrementAndGet(); val n = live.incrementAndGet(); if (n > peak) peak = n }
        fun leave() { live.decrementAndGet() }
    }

    /** The reader as it was: one new thread per call, left running when the caller is cancelled. */
    private suspend fun oldStyle(gauge: Gauge, workMs: Long): Int? =
        withTimeoutOrNull(25_000) {
            suspendCancellableCoroutine { cont ->
                thread(isDaemon = true) {
                    gauge.enter()
                    try { Thread.sleep(workMs) } finally { gauge.leave() }
                    if (cont.isActive) cont.resume(1)
                }
            }
        }

    private fun fling(cards: Int, call: suspend (Int) -> Unit) = runBlocking {
        val jobs = (0 until cards).map { i -> async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { call(i) } }
        delay(5)
        jobs.forEach { it.cancel() } // every card scrolled away
    }

    @Test
    fun beforeAndAfterOnAFlingOver200And1000Cards() {
        for (cards in listOf(200, 1000)) {
            val before = Gauge()
            fling(cards) { oldStyle(before, 300) }
            Thread.sleep(500)

            val after = Gauge()
            val runner = BoundedBlockingRunner(threads = 2, name = "test-frame")
            fling(cards) { runner.run(25_000) { after.enter(); try { Thread.sleep(300); 1 } finally { after.leave() } } }
            Thread.sleep(1500)
            println("BIGFOLDER-451 frame-readers cards=$cards before: started=${before.started.get()} peakConcurrent=${before.peak}; after: started=${after.started.get()} peakConcurrent=${after.peak}")
            assertTrue(before.peak > 2, "the old reader was expected to exceed 2 (was ${before.peak})")
            assertTrue(after.peak <= 2, "readers at once: ${after.peak}")
            assertTrue(after.started.get() <= 4, "cancelled cards must not start: ${after.started.get()}")
        }
    }

    @Test
    fun aJobThatIsNotCancelledReturnsItsResult() = runBlocking {
        val runner = BoundedBlockingRunner(threads = 2, name = "test-frame")
        assertEquals(7, runner.run(5_000) { 7 })
    }
}

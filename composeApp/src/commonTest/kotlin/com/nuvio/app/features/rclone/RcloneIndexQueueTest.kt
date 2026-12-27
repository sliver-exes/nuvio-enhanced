package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneIndexQueueTest {
    private fun waiting(q: IndexQueue) = q.waiting.map { it.remote }

    private fun queue(vararg remotes: String) =
        remotes.fold(IndexQueue()) { q, r -> q.enqueue(r, IndexMode.Full) }

    @Test
    fun remotesRunInTheOrderTheyJoin() {
        var q = queue("a", "b", "c")
        val (first, afterFirst) = q.takeNext()
        assertEquals("a", first?.remote)
        q = afterFirst
        assertEquals("a", q.running?.remote)
        assertEquals(listOf("b", "c"), waiting(q))
    }

    @Test
    fun onlyOneRunAtATime() {
        val (_, running) = queue("a", "b").takeNext()
        val (second, same) = running.takeNext()
        assertNull(second)
        assertEquals(running, same)
    }

    @Test
    fun finishFreesTheSlotOnlyForTheRemoteThatHoldsIt() {
        val (_, q) = queue("a", "b").takeNext()
        assertEquals("a", q.finish("b").running?.remote)
        assertNull(q.finish("a").running)
    }

    @Test
    fun enqueueingARemoteAlreadyInTheLineChangesNothing() {
        val q = queue("a", "b")
        assertEquals(q, q.enqueue("a", IndexMode.Full))
        val (_, running) = q.takeNext()
        assertEquals(running, running.enqueue("a", IndexMode.Full))
    }

    @Test
    fun aWaitingRecheckBecomesFullWhenAFullRunIsAsked() {
        val q = IndexQueue().enqueue("a", IndexMode.Due).enqueue("a", IndexMode.Full)
        assertEquals(IndexMode.Full, q.waiting.single().mode)
        assertEquals(IndexMode.Full, IndexQueue().enqueue("a", IndexMode.Full).enqueue("a", IndexMode.Due).waiting.single().mode)
    }

    @Test
    fun switchingARemoteOffDequeuesItAndEndsItsRun() {
        val (_, running) = queue("a", "b", "c").takeNext()
        val off = running.remove("a").remove("c")
        assertNull(off.running)
        assertEquals(listOf("b"), waiting(off))
        assertFalse(off.contains("a"))
    }

    @Test
    fun stopClearsTheRunAndTheLine() {
        val (_, running) = queue("a", "b").takeNext()
        assertTrue(running.clear().isEmpty)
    }

    @Test
    fun indexNowOnAWaitingRemoteMovesItToTheFrontWithoutTouchingTheRun() {
        val (_, running) = queue("a", "b", "c").takeNext()
        val p = running.prioritize("c")
        assertFalse(p.cancelRunning)
        assertEquals("a", p.queue.running?.remote)
        assertEquals(listOf("c", "b"), waiting(p.queue))
    }

    @Test
    fun indexNowPausesTheRunningRemoteAndRequeuesItRightBehind() {
        val (_, running) = queue("a", "b", "c").takeNext()
        assertEquals("a", running.running?.remote)
        val idle = queue("a", "b")
        assertEquals(listOf("b", "a"), waiting(idle.prioritize("b").queue))
        // "a" runs: it is paused for "x" and goes back right behind it, ahead of what already waited.
        val paused = IndexQueue(running = QueueEntry("a", IndexMode.Full), waiting = listOf(QueueEntry("b", IndexMode.Due)))
        val pp = paused.prioritize("x")
        assertTrue(pp.cancelRunning)
        assertNull(pp.queue.running)
        assertEquals(listOf("x", "a", "b"), waiting(pp.queue))
        assertEquals(IndexMode.Full, pp.queue.waiting.first().mode)
        assertEquals(IndexMode.Due, pp.queue.waiting.last().mode)
    }

    @Test
    fun indexNowOnTheRunningRemoteIsANoOp() {
        val (_, running) = queue("a", "b").takeNext()
        val p = running.prioritize("a")
        assertFalse(p.cancelRunning)
        assertEquals(running, p.queue)
    }

    @Test
    fun indexNowOnARemoteNotInTheLineJoinsAtTheFrontAsAFullRun() {
        val p = queue("a").prioritize("z")
        assertEquals(listOf("z", "a"), waiting(p.queue))
        assertEquals(IndexMode.Full, p.queue.waiting.first().mode)
    }

    @Test
    fun positionIsOneBased() {
        val q = queue("a", "b", "c")
        assertEquals(1, q.position("a"))
        assertEquals(3, q.position("c"))
        assertNull(q.position("x"))
    }

    @Test
    fun aRemoteSwitchedOnIsIndexedInFullOnlyWhenItHasNoIndex() {
        assertEquals(IndexMode.Full, modeForSwitchedOn(unindexed = true))
        assertEquals(IndexMode.Due, modeForSwitchedOn(unindexed = false))
    }

    @Test
    fun aSelectionChangeSplitsIntoSwitchedOnAndOff() {
        assertEquals(listOf("c") to listOf("a"), selectionChange(setOf("a", "b"), setOf("b", "c")))
        assertEquals(emptyList<String>() to emptyList(), selectionChange(setOf("a"), setOf("a")))
        // a fresh import: nothing was on, nothing is on
        assertEquals(emptyList<String>() to emptyList(), selectionChange(emptySet(), emptySet()))
    }
}

package com.nuvio.app.features.rclone

/** What a queued run lists: everything ("Index now", a remote just switched on) or only what is due (the recheck). */
internal enum class IndexMode { Full, Due }

internal data class QueueEntry(val remote: String, val mode: IndexMode)

/**
 * The order of index runs, as plain data so the rules can be tested without a clock or rclone. One run at a time
 * (the tpslimit is process-wide); the rest wait in [waiting], first in line first.
 *
 * Every operation returns a new queue. The ones that can end a run in progress say so, and the caller cancels the
 * run: its checkpoint stays in the index database, so the same remote continues from there next time.
 */
internal data class IndexQueue(
    val running: QueueEntry? = null,
    val waiting: List<QueueEntry> = emptyList(),
) {
    val isEmpty: Boolean get() = running == null && waiting.isEmpty()

    fun contains(remote: String): Boolean = running?.remote == remote || waiting.any { it.remote == remote }

    /** 1 for the next one to start, null when [remote] is not waiting. */
    fun position(remote: String): Int? = waiting.indexOfFirst { it.remote == remote }.takeIf { it >= 0 }?.plus(1)

    /**
     * Adds [remote] at the end. One already running or waiting stays where it is; a waiting [IndexMode.Due] entry
     * becomes [IndexMode.Full] when the new request is a full one.
     */
    fun enqueue(remote: String, mode: IndexMode): IndexQueue {
        if (running?.remote == remote) return this
        val at = waiting.indexOfFirst { it.remote == remote }
        if (at < 0) return copy(waiting = waiting + QueueEntry(remote, mode))
        if (mode == IndexMode.Full && waiting[at].mode == IndexMode.Due) {
            return copy(waiting = waiting.toMutableList().also { it[at] = QueueEntry(remote, IndexMode.Full) })
        }
        return this
    }

    /** Switching a remote off: gone from the line, and its run (if any) is to be cancelled. */
    fun remove(remote: String): IndexQueue = copy(
        running = running?.takeIf { it.remote != remote },
        waiting = waiting.filter { it.remote != remote },
    )

    /** Stop: nothing running, nothing waiting. */
    fun clear(): IndexQueue = IndexQueue()

    /**
     * "Index now": [remote] goes to the front as a full run. A run of another remote is paused and requeued right
     * behind it. [Prioritized.cancelRunning] is true then. A remote that is already running changes nothing.
     */
    fun prioritize(remote: String): Prioritized {
        if (running?.remote == remote) return Prioritized(this, cancelRunning = false)
        val entry = QueueEntry(remote, IndexMode.Full)
        val others = waiting.filter { it.remote != remote }
        val paused = running
        return if (paused == null) {
            Prioritized(copy(waiting = listOf(entry) + others), cancelRunning = false)
        } else {
            Prioritized(IndexQueue(running = null, waiting = listOf(entry, paused) + others), cancelRunning = true)
        }
    }

    /** Moves the head of the line into [running]. Null when a run is under way or nothing waits. */
    fun takeNext(): Pair<QueueEntry?, IndexQueue> {
        if (running != null || waiting.isEmpty()) return null to this
        val head = waiting.first()
        return head to IndexQueue(running = head, waiting = waiting.drop(1))
    }

    /** A run ended on its own (done, failed or cancelled): frees the slot if [remote] still holds it. */
    fun finish(remote: String): IndexQueue = if (running?.remote == remote) copy(running = null) else this

    class Prioritized(val queue: IndexQueue, val cancelRunning: Boolean)
}

/** Which mode a remote that was just switched on starts in: a full first index, else the normal recheck. */
internal fun modeForSwitchedOn(unindexed: Boolean): IndexMode = if (unindexed) IndexMode.Full else IndexMode.Due

/** Remotes whose switch changed between two selections: (switched on, switched off). */
internal fun selectionChange(before: Set<String>, after: Set<String>): Pair<List<String>, List<String>> =
    (after - before).sorted() to (before - after).sorted()

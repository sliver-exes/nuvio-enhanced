package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * When the engine is idle. rclone starts when Cloud is first used (the Cloud tab, a cloud stream, indexing or a
 * download) and is never torn down: the Go runtime inside the library cannot be stopped and started again in one
 * process. What idle means here is that its local servers are stopped and the freed memory is handed back, five minutes
 * after the last rc call. Nothing is trimmed while a player is open or a hold ([holdFor]) is running, since a
 * playing file is read through a server that nothing else talks to.
 */
internal class RcloneIdleTracker(
    private val idleMs: Long = IDLE_STOP_MS,
    private val now: () -> Long,
) {
    private val lock = SynchronizedObject()
    private var lastActivityMs = now()
    private var holdUntilMs = 0L
    private var trimmed = false

    /** Any rc call or request for a server address counts as use. */
    fun touch() = synchronized(lock) {
        lastActivityMs = now()
        trimmed = false
    }

    /** Keeps the servers up for [ms] more, whatever else is going on: a handed-out URL stays valid, a download keeps reading. */
    fun holdFor(ms: Long) = synchronized(lock) {
        holdUntilMs = maxOf(holdUntilMs, now() + ms)
        lastActivityMs = now()
        trimmed = false
    }

    /** True once, when nothing has happened for the idle time and nothing holds the engine. [busy] is a player being open. */
    fun shouldTrim(busy: Boolean): Boolean = synchronized(lock) {
        val t = now()
        !trimmed && !busy && t >= holdUntilMs && t - lastActivityMs >= idleMs
    }

    /** Call after a trim; the next one waits for new activity. */
    fun markTrimmed() = synchronized(lock) { trimmed = true }

    companion object {
        const val IDLE_STOP_MS = 5 * 60_000L

        /** A server address handed to the stream list stays valid at least this long. */
        const val PLAYBACK_HOLD_MS = 20 * 60_000L

        /** An external player reads the server on its own, with no way for the app to see it pause or stop. */
        const val EXTERNAL_PLAYER_HOLD_MS = 4 * 60 * 60_000L
    }
}

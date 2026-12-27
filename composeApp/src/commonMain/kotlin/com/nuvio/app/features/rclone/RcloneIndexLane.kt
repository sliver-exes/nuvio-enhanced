package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The slow lane every index call goes through, so indexing stays invisible: one rc call in flight, at most
 * [INDEX_TPS] calls started per second, a pause after every page, and no call at all while [gate] says the device is
 * busy (a player is open, warm, battery saver, low battery, low storage). The process-wide rclone tpslimit (12) is
 * untouched; this is the index's own, smaller budget on top of it, kept in the app because rclone has one limit per
 * process.
 */
internal class IndexLane(
    private val now: () -> Long,
    private val gate: () -> IndexPause? = { null },
    private val minGapMs: Long = MIN_GAP_MS,
    private val pageGapMs: Long = PAGE_GAP_MS,
    private val recheckMs: Long = RcloneIndexGate.RECHECK_MS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val one = Mutex()
    private val lock = SynchronizedObject()
    private var lastStartMs = Long.MIN_VALUE / 2
    private var lastEndMs = Long.MIN_VALUE / 2
    private var inFlight = 0
    private var peak = 0
    private var calls = 0

    /** The most calls that were inside the lane at once. */
    val peakInFlight: Int get() = synchronized(lock) { peak }

    val callCount: Int get() = synchronized(lock) { calls }

    /** Runs [block] as the only call in flight, after the gate is open and the pacing allows it. */
    suspend fun <T> slot(block: suspend () -> T): T = one.withLock {
        // The gate is looked at again after every wait, so a call never starts into a pause that began while it waited.
        while (true) {
            if (gate() != null) {
                sleep(recheckMs)
                continue
            }
            val wait = maxOf(lastStartMs + minGapMs, lastEndMs + pageGapMs) - now()
            if (wait > 0) {
                sleep(wait)
                continue
            }
            break
        }
        synchronized(lock) {
            lastStartMs = now()
            inFlight++
            calls++
            peak = maxOf(peak, inFlight)
        }
        try {
            block()
        } finally {
            synchronized(lock) {
                lastEndMs = now()
                inFlight--
            }
        }
    }

    companion object {
        /** The index's own transactions-per-second budget. */
        const val INDEX_TPS = 2.0

        /** 1000 ms / [INDEX_TPS]: two list calls are never started closer than this. */
        const val MIN_GAP_MS = 500L

        /** Rest after each page, so the phone sees a trickle: a page is read, written, and then nothing for a while. */
        const val PAGE_GAP_MS = 1_000L

        /** One thread for the whole index: listing, parsing and the database writes. */
        @OptIn(ExperimentalCoroutinesApi::class)
        val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

        /** The lane of the app, gated by the device conditions. */
        val shared: IndexLane by lazy {
            IndexLane(now = { com.nuvio.app.features.library.LibraryClock.nowEpochMs() }, gate = { RcloneIndexGate.pauseReason() })
        }
    }
}

/** An [RcloneIndexSource] whose every call, rclone's feature probe included, goes through [lane]. */
internal class SlowLaneSource(
    private val inner: RcloneIndexSource,
    private val lane: IndexLane,
) : RcloneIndexSource {
    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage =
        lane.slot { inner.list(remote, path, recursive) }

    override suspend fun listSubtree(remote: String, path: String): IndexPage =
        lane.slot { inner.listSubtree(remote, path) }

    override suspend fun supportsListR(remote: String): Boolean = lane.slot { inner.supportsListR(remote) }
}

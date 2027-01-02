package com.nuvio.app.features.downloads

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * How many connections the running downloads hold on each server. One file gets up to [SEGMENT_COUNT]
 * connections, but a host is never asked for more than [capPerHost] at once across all downloads
 * (many servers answer 429 or drop connections past that), and a file always keeps at least two.
 */
internal class DownloadHostBudget(private val capPerHost: Int = HOST_CONNECTION_CAP) {
    private val lock = SynchronizedObject()
    private val inUse = HashMap<String, Int>()

    /** A claim on [count] connections of [origin]; [release] gives them back once. */
    inner class Lease internal constructor(val count: Int, private val origin: String?) {
        private var released = false

        fun release() {
            val key = origin ?: return
            synchronized(lock) {
                if (released) return
                released = true
                val left = (inUse[key] ?: 0) - count
                if (left > 0) inUse[key] = left else inUse.remove(key)
            }
        }
    }

    /** Claims up to [wanted] connections for a new plan. */
    fun lease(url: String, wanted: Int): Lease {
        val origin = rangeOrigin(url) ?: return Lease(wanted, null)
        synchronized(lock) {
            val free = capPerHost - (inUse[origin] ?: 0)
            val granted = minOf(wanted, free).coerceAtLeast(minOf(2, wanted))
            inUse[origin] = (inUse[origin] ?: 0) + granted
            return Lease(granted, origin)
        }
    }

    /** Counts a plan that is already fixed (a resumed one) without trimming it. */
    fun hold(url: String, count: Int): Lease {
        val origin = rangeOrigin(url) ?: return Lease(count, null)
        synchronized(lock) { inUse[origin] = (inUse[origin] ?: 0) + count }
        return Lease(count, origin)
    }

    fun usedBy(url: String): Int = rangeOrigin(url)?.let { synchronized(lock) { inUse[it] ?: 0 } } ?: 0

    companion object {
        const val HOST_CONNECTION_CAP = 16
    }
}

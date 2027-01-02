package com.nuvio.app.features.downloads

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

// fork:hosts — what a download learns about how many connections a host allows (issue 23). Fork-only file.

/** A browser's User-Agent; the link's own headers win, this only fills in when it carries none. */
internal const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

/**
 * The headers every request of a download sends (the first GET, the probe, each segment, each retry): the link's own
 * headers, plus a browser User-Agent when it has none, so a host that checks for a browser sees the same client on
 * every request instead of the HTTP library's name on some and a browser on others.
 */
internal fun downloadRequestHeaders(headers: Map<String, String>): Map<String, String> =
    if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) headers
    else headers + ("User-Agent" to BROWSER_USER_AGENT)

/** Statuses a protective host answers a request with (a cap, a token); a later try with fewer connections can succeed. 5xx keep their own retries. */
internal fun isHostRefusalStatus(statusCode: Int): Boolean =
    statusCode == 401 || statusCode == 403 || statusCode == 429

/** Seconds-ish wait before the [attempt]th retry of a refused request: 1, 2, 4, 8, 8 ... */
internal fun refusalBackoffMillis(attempt: Int): Long = 1_000L shl (attempt - 1).coerceIn(0, 3)

/** Refusals of one request a download waits out before it gives up on the link (then the source is looked up again). */
internal const val REFUSAL_RETRIES = 5

/**
 * How many connections each host takes, learned while downloading and kept for the process. A refusal halves the
 * host's share (never under one); a file that finished with no refusal raises it by one, up to what was asked for.
 */
internal object AdaptiveHostLimits {
    private val lock = SynchronizedObject()
    private val limits = HashMap<String, Int>()

    fun hostOf(url: String): String =
        url.substringAfter("://", url).substringBefore('/').substringBefore('?').substringBefore('#').lowercase()

    /** Connections to use for [url] when [wanted] are asked for. */
    fun allowed(url: String, wanted: Int): Int = synchronized(lock) {
        (limits[hostOf(url)] ?: wanted).coerceIn(1, maxOf(1, wanted))
    }

    /** The host refused with [inUse] connections open; returns the share to use from now on. */
    fun refused(url: String, inUse: Int): Int = synchronized(lock) {
        val next = (inUse / 2).coerceAtLeast(1)
        val host = hostOf(url)
        val current = limits[host]
        if (current == null || next < current) limits[host] = next
        limits[host]!!
    }

    /** A file finished with [used] connections and no refusal: the host may take one more. */
    fun clean(url: String, used: Int, wanted: Int) = synchronized(lock) {
        val host = hostOf(url)
        val current = limits[host] ?: return@synchronized
        if (used >= current && current < wanted) limits[host] = current + 1
    }

    private val bestByHost = HashMap<String, Int>()

    /** The connection count that gave this host its best speed, if a run found it. */
    fun bestFor(url: String): Int? = synchronized(lock) { bestByHost[hostOf(url)] }

    fun rememberBest(url: String, count: Int) = synchronized(lock) { bestByHost[hostOf(url)] = count.coerceAtLeast(1) }

    internal fun reset() = synchronized(lock) {
        limits.clear()
        bestByHost.clear()
    }
}

/** The steps the Auto ramp climbs: 1, 2, 4, 8, 16, 32. */
internal val RAMP_STEPS = listOf(1, 2, 4, 8, 16, 32)

/** How much faster the whole download must get for the next step to count as worth it. */
internal const val RAMP_GAIN = 1.15

/**
 * Auto connections for one file: climbs [RAMP_STEPS] from [start] while the total speed keeps rising by [RAMP_GAIN]
 * per step, and stops at the last count that paid (or [max]). Feed it one speed sample per window at the current count.
 */
internal class RampPlanner(start: Int, private val max: Int) {
    var current: Int = start.coerceIn(1, max.coerceAtLeast(1))
        private set
    var best: Int = current
        private set
    var settled: Boolean = false
        private set
    private var lastSpeed = -1.0

    /** The count to run at from now on when this sample changed it, else null. */
    fun onSample(bytesPerSecond: Double): Int? {
        if (settled) return null
        if (lastSpeed >= 0.0 && bytesPerSecond < lastSpeed * RAMP_GAIN) {
            settled = true
            current = best
            return best
        }
        best = current
        lastSpeed = bytesPerSecond
        val next = RAMP_STEPS.firstOrNull { it > current && it <= max }
        if (next == null) {
            settled = true
            return null
        }
        current = next
        return next
    }

    /** The host refused at [count] connections: stay there and never climb again in this file. */
    fun stopAt(count: Int) {
        settled = true
        current = count.coerceAtLeast(1)
        best = minOf(best, current)
    }
}

/** "Connections per download": Auto ramps per host, the others are a fixed count (1 = no parallel ranges). */
internal enum class ConnectionsSetting(val storageValue: String, val count: Int?) {
    Auto("auto", null),
    One("1", 1),
    Two("2", 2),
    Four("4", 4),
    Eight("8", 8),
    Sixteen("16", 16),
    ThirtyTwo("32", 32);

    /** The most connections a file may open under this setting. */
    val maxConnections: Int get() = count ?: SEGMENT_COUNT_MAX

    companion object {
        val DEFAULT = Auto

        fun fromStorage(value: String?): ConnectionsSetting = entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}

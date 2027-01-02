package com.nuvio.app.features.downloads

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

/** Statuses a busy or protective host answers a parallel request with; a later try with fewer connections can succeed. */
internal fun isHostRefusalStatus(statusCode: Int): Boolean =
    statusCode == 401 || statusCode == 403 || statusCode == 429 || statusCode == 503

/** Seconds-ish wait before the [attempt]th retry of a refused request: 1, 2, 4, 8, 8 ... */
internal fun refusalBackoffMillis(attempt: Int): Long = 1_000L shl (attempt - 1).coerceIn(0, 3)

/** Refusals of one request a download waits out before it gives up on the link (then the source is looked up again). */
internal const val REFUSAL_RETRIES = 5

/**
 * How many connections each host takes, learned while downloading and kept for the process. A refusal halves the
 * host's share (never under one); a file that finished with no refusal raises it by one, up to what was asked for.
 */
internal object AdaptiveHostLimits {
    private val lock = Any()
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

    internal fun reset() = synchronized(lock) { limits.clear() }
}

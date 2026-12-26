package com.nuvio.app.core.network

import io.ktor.http.fromHttpToGmtDate
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.delay

/** At most [count] calls in any window of [windowMs]. */
internal class LimitRule(val count: Int, val windowMs: Long)

/**
 * Sliding-window limiter over several [LimitRule]s at once. [reserve] never blocks: it books the next free slot and
 * returns how long the caller has to wait for it, so the caller can sleep outside any lock. Slots are handed out in
 * order, so a burst of callers is spread out instead of released together.
 */
internal class SlotLimiter(private val rules: List<LimitRule>) {
    private val lock = SynchronizedObject()
    private val grants = ArrayList<Long>()
    private val longestWindow = rules.maxOfOrNull { it.windowMs } ?: 0L

    fun reserve(nowMs: Long): Long = synchronized(lock) {
        var at = maxOf(nowMs, grants.lastOrNull() ?: nowMs)
        for (rule in rules) {
            if (rule.count <= 0) continue
            // The call that has to fall out of the window first is the rule.count-th most recent grant.
            val index = grants.size - rule.count
            if (index >= 0) at = maxOf(at, grants[index] + rule.windowMs)
        }
        grants += at
        // Anything older than the longest window can no longer matter.
        val cutoff = at - longestWindow
        var drop = 0
        while (drop < grants.size - 1 && grants[drop] < cutoff) drop++
        if (drop > 0) grants.subList(0, drop).clear()
        at - nowMs
    }
}

/** One service whose calls share a limit. [documented] says where the numbers come from, or that they are unknown. */
internal enum class GatedService(
    val label: String,
    val hosts: List<String>,
    val reads: List<LimitRule>,
    val writes: List<LimitRule>,
    val documented: String,
) {
    // developer.themoviedb.org/docs/rate-limiting: the old 40 per 10 s limit is gone; "upper limits ... somewhere in
    // the 40 requests per second range". 25 per second stays well under it.
    Tmdb(
        "TMDB", listOf("api.themoviedb.org", "api.tmdb.org"),
        reads = listOf(LimitRule(25, 1_000)),
        writes = listOf(LimitRule(25, 1_000)),
        documented = "documented: about 40 requests per second upper limit",
    ),

    // docs.anilist.co/guide/rate-limiting: 90 per minute, "currently ... degraded ... 30 requests per minute", plus an
    // undocumented burst limiter. 25 per minute and 1.5 s apart.
    AniList(
        "AniList", listOf("graphql.anilist.co", "anilist.co"),
        reads = listOf(LimitRule(25, 60_000), LimitRule(1, 1_500)),
        writes = listOf(LimitRule(25, 60_000), LimitRule(1, 1_500)),
        documented = "documented: 90 per minute, 30 while degraded; burst limit unknown",
    ),

    // Kitsu publishes no number that could be found: unknown. A conservative 3 per second is used.
    Kitsu(
        "Kitsu", listOf("kitsu.io", "kitsu.app"),
        reads = listOf(LimitRule(3, 1_000)),
        writes = listOf(LimitRule(3, 1_000)),
        documented = "unknown (no published limit); 3 per second assumed",
    ),

    // Trakt API docs, "Rate Limiting": 1000 GET calls per 5 minutes and 1 POST/PUT/DELETE call per second for an
    // authenticated user. The docs site could not be re-read when this was written, so treat the numbers as to be
    // re-checked. 800 per 5 minutes and 3 per second stay under them.
    Trakt(
        "Trakt", listOf("api.trakt.tv"),
        reads = listOf(LimitRule(3, 1_000), LimitRule(800, 300_000)),
        writes = listOf(LimitRule(1, 1_100)),
        documented = "documented (to re-check): 1000 GET per 5 min, 1 write per second",
    );

    companion object {
        fun forUrl(url: String): GatedService? {
            val host = hostOf(url) ?: return null
            return entries.firstOrNull { service -> service.hosts.any { host == it || host.endsWith(".$it") } }
        }

        internal fun hostOf(url: String): String? {
            val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
            if (afterScheme.isEmpty()) return null
            return afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                .substringAfter('@').substringBefore(':').lowercase().takeIf { it.isNotEmpty() }
        }
    }
}

/** What a response means for the service's shared cooldown. */
internal object RateLimitPolicy {
    const val MAX_COOLDOWN_MS = 120_000L
    const val DEFAULT_COOLDOWN_MS = 5_000L
    const val NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun isLimited(status: Int, retryAfter: String?): Boolean =
        status == 429 || (status == 503 && !retryAfter.isNullOrBlank())

    /** Retry-After as seconds or an HTTP date; unreadable or missing falls back to a short pause. */
    fun cooldownMs(retryAfter: String?, nowMs: Long): Long {
        val value = retryAfter?.trim().orEmpty()
        val fromSeconds = value.toLongOrNull()?.coerceIn(0L, MAX_COOLDOWN_MS / 1_000L)?.times(1_000L)
        val fromDate = if (fromSeconds == null && value.isNotEmpty()) {
            runCatching { value.fromHttpToGmtDate().timestamp - nowMs }.getOrNull()
        } else {
            null
        }
        return (fromSeconds ?: fromDate ?: DEFAULT_COOLDOWN_MS).coerceIn(1_000L, MAX_COOLDOWN_MS)
    }
}

/**
 * The shared limiter of one [GatedService]: reads and writes have their own slots, and one cooldown (set by a 429 or
 * a 503 with Retry-After) holds back every caller of the service, so a rate limit never turns into a retry storm.
 */
internal class ServiceLimiter(
    val service: GatedService,
    private val nowMs: () -> Long,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val reads = SlotLimiter(service.reads)
    private val writes = SlotLimiter(service.writes)
    private val lock = SynchronizedObject()
    private var cooldownUntil = 0L

    suspend fun acquire(write: Boolean) {
        val wait = (if (write) writes else reads).reserve(nowMs())
        if (wait > 0) pause(wait)
        while (true) {
            val remaining = synchronized(lock) { cooldownUntil } - nowMs()
            if (remaining <= 0) return
            pause(remaining)
        }
    }

    /** Starts (or extends) the cooldown. Returns how long it lasts from now. */
    fun coolDown(retryAfter: String?): Long {
        val now = nowMs()
        val ms = RateLimitPolicy.cooldownMs(retryAfter, now)
        synchronized(lock) { cooldownUntil = maxOf(cooldownUntil, now + ms) }
        return ms
    }
}

/** A "no match" answer remembered for [ttlMs]; bounded, oldest first. */
internal class NegativeCache(private val nowMs: () -> Long, private val ttlMs: Long, private val max: Int = 500) {
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, Long>()

    fun has(key: String): Boolean = synchronized(lock) {
        val at = entries[key] ?: return false
        if (nowMs() - at >= ttlMs) {
            entries.remove(key)
            false
        } else {
            true
        }
    }

    fun put(key: String) = synchronized(lock) {
        entries.remove(key)
        entries[key] = nowMs()
        while (entries.size > max) entries.remove(entries.keys.first())
    }
}

package com.nuvio.app.core.network

import co.touchlab.kermit.Logger
import io.ktor.util.date.GMTDate
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** The status of a finished call and its Retry-After header, which is all the gate reads from an answer. */
internal class GateOutcome(val status: Int, val retryAfter: String?)

/**
 * The one place every call to TMDB, AniList, Kitsu and Trakt passes through (see the http helpers in AddonHttp.kt):
 * a limiter shared by the whole app per service, one request for the same GET asked twice at once, and a cooldown that
 * honours Retry-After after a 429 (or a 503 that carries one). The gate only paces and dedupes: the request itself,
 * its body handling and its errors are the caller's own and pass through untouched.
 * Hosts that are not one of these services never get here.
 */
internal object ServiceGates {
    private val log = Logger.withTag("ServiceGate")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val limiters = HashMap<GatedService, ServiceLimiter>()
    private val inFlight = HashMap<String, Deferred<Result<Any?>>>()

    private fun limiterFor(service: GatedService): ServiceLimiter = synchronized(lock) {
        limiters.getOrPut(service) { ServiceLimiter(service, { GMTDate().timestamp }) }
    }

    /**
     * Runs [send] when the service's limiter allows it. [outcome] tells the gate the status of the result or of the
     * failure ([send] threw), or null when there is none to read. A GET asked twice at once shares one [send];
     * [dedupeKey] separates calls whose answers differ in shape (text or raw).
     */
    suspend fun <T> execute(
        service: GatedService,
        method: String,
        url: String,
        headers: Map<String, String>,
        dedupeKey: String = "",
        outcome: (Result<T>) -> GateOutcome?,
        send: suspend () -> T,
    ): T {
        val read = method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true)
        val get = method.equals("GET", ignoreCase = true)
        val limiter = limiterFor(service)

        suspend fun once(): Result<T> {
            limiter.acquire(write = !read)
            val result = runCatching { send() }
            val seen = outcome(result)
            if (seen != null && RateLimitPolicy.isLimited(seen.status, seen.retryAfter)) {
                val ms = limiter.coolDown(seen.retryAfter)
                // No URL here: a TMDB URL carries the API key.
                log.w { "${service.label} answered ${seen.status}; all ${service.label} calls wait ${ms / 1000} s (Retry-After: ${seen.retryAfter ?: "none"})" }
            }
            return result
        }

        if (!get) return once().getOrThrow()
        val key = "$dedupeKey\n$url\n${headers.entries.sortedBy { it.key.lowercase() }.joinToString("\n") { "${it.key}=${it.value}" }}"
        val shared = synchronized(lock) {
            inFlight[key] ?: scope.async<Result<Any?>> {
                try {
                    once()
                } finally {
                    synchronized(lock) { inFlight.remove(key) }
                }
            }.also { inFlight[key] = it }
        }
        @Suppress("UNCHECKED_CAST")
        return (shared.await() as Result<T>).getOrThrow()
    }
}

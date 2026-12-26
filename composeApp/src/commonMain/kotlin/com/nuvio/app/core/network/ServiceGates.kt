package com.nuvio.app.core.network

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.RawHttpResponse
import io.ktor.util.date.GMTDate
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * The one place every call to TMDB, AniList, Kitsu and Trakt passes through (see the http helpers in AddonHttp.kt):
 * a limiter shared by the whole app per service, one request for the same GET asked twice at once, a cooldown that
 * honours Retry-After after a 429 (or a 503 that carries one), and a 7-day memory of TMDB 404s.
 * Hosts that are not one of these services never get here.
 */
internal object ServiceGates {
    private val log = Logger.withTag("ServiceGate")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val limiters = HashMap<GatedService, ServiceLimiter>()
    private val inFlight = HashMap<String, Deferred<RawHttpResponse>>()
    private val negative = NegativeCache({ GMTDate().timestamp }, RateLimitPolicy.NEGATIVE_TTL_MS)

    private fun limiterFor(service: GatedService): ServiceLimiter = synchronized(lock) {
        limiters.getOrPut(service) { ServiceLimiter(service, { GMTDate().timestamp }) }
    }

    suspend fun execute(
        service: GatedService,
        method: String,
        url: String,
        headers: Map<String, String>,
        send: suspend () -> RawHttpResponse,
    ): RawHttpResponse {
        val read = method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true)
        val get = method.equals("GET", ignoreCase = true)
        val negativeKey = if (get && service == GatedService.Tmdb) url else null
        if (negativeKey != null && negative.has(negativeKey)) {
            return RawHttpResponse(404, "Not Found", url, "", emptyMap())
        }
        val limiter = limiterFor(service)

        suspend fun once(): RawHttpResponse {
            limiter.acquire(write = !read)
            val response = send()
            val retryAfter = response.headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value
            if (RateLimitPolicy.isLimited(response.status, retryAfter)) {
                val ms = limiter.coolDown(retryAfter)
                // No URL here: a TMDB URL carries the API key.
                log.w { "${service.label} answered ${response.status}; all ${service.label} calls wait ${ms / 1000} s (Retry-After: ${retryAfter ?: "none"})" }
            } else if (negativeKey != null && response.status == 404) {
                negative.put(negativeKey)
            }
            return response
        }

        if (!get) return once()
        val key = "$url\n${headers.entries.sortedBy { it.key.lowercase() }.joinToString("\n") { "${it.key}=${it.value}" }}"
        val shared = synchronized(lock) {
            inFlight[key] ?: scope.async {
                try {
                    once()
                } finally {
                    synchronized(lock) { inFlight.remove(key) }
                }
            }.also { inFlight[key] = it }
        }
        return shared.await()
    }
}

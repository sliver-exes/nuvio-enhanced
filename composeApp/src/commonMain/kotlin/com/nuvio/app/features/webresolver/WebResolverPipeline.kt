package com.nuvio.app.features.webresolver

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

private const val LOG_TAG = "WebResolver"

private const val HTTP_TIER_TIMEOUT_MS = 4_000L
private const val HIDDEN_TIER_TIMEOUT_MS = 10_000L

/** The page is read up to this many bytes; a media file answers a Range request with a slice of this size. */
private const val PAGE_READ_BYTES = 512 * 1024

/** One reply of [WebResolverHttp]: the final address after redirects, headers keyed lowercase, the body start. */
internal class WebResolverReply(
    val status: Int,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/** The pipeline's one network call, so a test can stand in for the network. */
internal fun interface WebResolverHttp {
    suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): WebResolverReply?
}

/** GET through the app's shared client, following redirects. Network errors give null; cancellation propagates. */
internal val platformWebResolverHttp = WebResolverHttp { url, headers, maxBytes ->
    try {
        val response = httpRequestRaw(
            method = "GET",
            url = url,
            headers = headers.filterKeys { !it.equals("Range", ignoreCase = true) } + ("Range" to "bytes=0-${maxBytes - 1}"),
            body = "",
            maxResponseBodyBytes = maxBytes,
        )
        WebResolverReply(response.status, response.url, response.headers, response.bodyBytes)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }
}

/** A tier that tries to reach the file without showing anything; null means it found nothing. */
internal fun interface WebResolverStep {
    suspend fun resolve(request: WebResolverRequest): WebResolverCapture?
}

/** An automatic tier with its time budget. [name] is what the log says; it never carries an address. */
internal class WebResolverTier(val name: String, val timeoutMs: Long, val step: WebResolverStep)

/**
 * Runs [tiers] in order and returns the first capture, or null when none found the file (the caller
 * then falls back to the visible browser). A tier that times out or fails counts as a miss; cancelling
 * the caller cancels the running tier. Each outcome is logged by tier name only.
 */
internal suspend fun runAutomaticTiers(
    request: WebResolverRequest,
    tiers: List<WebResolverTier>,
    log: (String) -> Unit = { InAppLogger.debug(LOG_TAG, it) },
): WebResolverCapture? {
    for (tier in tiers) {
        var capture: WebResolverCapture? = null
        val outcome = try {
            capture = withTimeout(tier.timeoutMs) { tier.step.resolve(request) }
            if (capture != null) "hit" else "miss"
        } catch (timeout: TimeoutCancellationException) {
            "timeout"
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            "error ${error::class.simpleName}"
        }
        log("tier=${tier.name} $outcome")
        if (capture != null) return capture
    }
    return null
}

/**
 * Tier 1: reads the page with the source's own headers. A file answer ends it; an HTML answer is
 * searched for candidate links (see [extractCandidateUrls]) and each is probed in rank order.
 */
internal suspend fun resolveOverHttp(
    request: WebResolverRequest,
    http: WebResolverHttp,
    log: (String) -> Unit = { InAppLogger.debug(LOG_TAG, it) },
): WebResolverCapture? {
    val page = http.get(request.url, request.headers, PAGE_READ_BYTES) ?: return null
    if (page.status !in 200..299) return null
    if (isMediaReply(page.headers["content-type"], page.headers["content-disposition"], page.body)) {
        return WebResolverCapture(page.url, captureHeaders(request.headers, null, null, null, request.url, page.url))
    }
    if (!isLandingPageResponse(page.headers["content-type"], page.body)) return null
    val candidates = extractCandidateUrls(page.body.decodeToString(), page.url, request.acceptArchives)
    log("tier=http candidates=${candidates.size}")
    return probeCandidates(candidates, request.headers, page.url, cookie = null, http = http, sourceUrl = request.url)
}

/**
 * Probes [candidates] in order with the 1 KB request and returns the first that is a file, with the
 * headers that fetched it ([pageUrl] as Referer, [cookie] if any). Authorization and Cookie from
 * [pageHeaders] go only to candidates on the host of [sourceUrl], the address those headers were issued for.
 */
internal suspend fun probeCandidates(
    candidates: List<String>,
    pageHeaders: Map<String, String>,
    pageUrl: String,
    cookie: String?,
    http: WebResolverHttp,
    sourceUrl: String = pageUrl,
    userAgent: String? = null,
): WebResolverCapture? {
    for (candidate in candidates) {
        val headers = captureHeaders(pageHeaders, userAgent, pageUrl, cookie, sourceUrl, candidate)
        val reply = http.get(candidate, headers, LANDING_PROBE_BYTES) ?: continue
        if (reply.status !in 200..299) continue
        if (isMediaReply(reply.headers["content-type"], reply.headers["content-disposition"], reply.body)) {
            return WebResolverCapture(
                reply.url,
                captureHeaders(pageHeaders, userAgent, pageUrl, cookie, sourceUrl, reply.url),
            )
        }
    }
    return null
}

/** The automatic tiers in the order they run: plain HTTP, then the hidden page view. */
internal fun defaultWebResolverTiers(http: WebResolverHttp = platformWebResolverHttp): List<WebResolverTier> = listOf(
    WebResolverTier("http", HTTP_TIER_TIMEOUT_MS) { request -> resolveOverHttp(request, http) },
    WebResolverTier("hidden-web", HIDDEN_TIER_TIMEOUT_MS) { request -> HiddenWebResolverHost.resolve(request, http) },
)

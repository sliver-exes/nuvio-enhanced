package com.nuvio.app.features.addons

import com.nuvio.app.core.network.GatedService
import com.nuvio.app.core.network.RateLimitPolicy
import com.nuvio.app.core.network.ServiceGates
import io.ktor.util.date.GMTDate
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString

/** Same cap as the platform text helpers. */
private const val GatedTextMaxBytes = 16 * 1024 * 1024
private const val RetryOnceUpToMs = 30_000L

private val JsonAccept = mapOf("Accept" to "application/json")
private val JsonBody = mapOf("Accept" to "application/json", "Content-Type" to "application/json")

suspend fun httpGetText(url: String): String {
    val service = GatedService.forUrl(url) ?: return platformHttpGetText(url)
    return gatedText(service, "GET", url, JsonAccept, "")
}

suspend fun httpPostJson(url: String, body: String): String {
    val service = GatedService.forUrl(url) ?: return platformHttpPostJson(url, body)
    return gatedText(service, "POST", url, JsonBody, body)
}

suspend fun httpGetTextWithHeaders(url: String, headers: Map<String, String>): String {
    val service = GatedService.forUrl(url) ?: return platformHttpGetTextWithHeaders(url, headers)
    return gatedText(service, "GET", url, JsonAccept + headers, "")
}

suspend fun httpPostJsonWithHeaders(url: String, body: String, headers: Map<String, String>): String {
    val service = GatedService.forUrl(url) ?: return platformHttpPostJsonWithHeaders(url, body, headers)
    return gatedText(service, "POST", url, JsonBody + headers, body)
}

suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean = true,
    maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    /** When present, sends these bytes verbatim instead of UTF-8 encoding [body]. */
    bodyBytes: ByteArray? = null,
): RawHttpResponse {
    val service = GatedService.forUrl(url)
        ?: return platformHttpRequestRaw(method, url, headers, body, followRedirects, maxResponseBodyBytes, bodyBytes)
    return ServiceGates.execute(service, method, url, headers) {
        platformHttpRequestRaw(method, url, headers, body, followRedirects, maxResponseBodyBytes, bodyBytes)
    }
}

/**
 * A text call to a rate-limited service. It reads the status itself (the platform text helpers only throw), so a 429
 * is seen with its Retry-After; a GET is tried once more after a short cooldown, anything longer is reported.
 */
private suspend fun gatedText(
    service: GatedService,
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
): String {
    var attempt = 0
    while (true) {
        val response = ServiceGates.execute(service, method, url, headers) {
            platformHttpRequestRaw(method, url, headers, body, true, GatedTextMaxBytes, null)
        }
        val retryAfter = response.headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value
        val limited = RateLimitPolicy.isLimited(response.status, retryAfter)
        if (limited && method == "GET" && attempt == 0 &&
            RateLimitPolicy.cooldownMs(retryAfter, GMTDate().timestamp) <= RetryOnceUpToMs
        ) {
            attempt++
            continue
        }
        if (response.status !in 200..299) {
            throw IllegalStateException(getString(Res.string.network_request_failed_http, response.status))
        }
        if (response.body.isBlank()) {
            throw IllegalStateException(getString(Res.string.network_empty_response_body))
        }
        return response.body
    }
}

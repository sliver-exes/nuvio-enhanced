package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString

private const val TRAKT_GET_MAX_ATTEMPTS = 3

/**
 * GET against the Trakt API that retries a rate limit (429) or a server error once or twice,
 * waiting for the Retry-After the server sent. Returns the last response, so the caller still
 * decides what a non-success status means. A cancellation during the wait propagates.
 */
internal suspend fun traktGetWithRetry(
    url: String,
    headers: Map<String, String>,
    sleep: suspend (Long) -> Unit = { delayMs -> delay(delayMs) },
    request: suspend (url: String, headers: Map<String, String>) -> RawHttpResponse = { requestUrl, requestHeaders ->
        httpRequestRaw(
            method = "GET",
            url = requestUrl,
            headers = mapOf("Accept" to "application/json") + requestHeaders,
            body = "",
            followRedirects = true,
        )
    },
): RawHttpResponse {
    var attempt = 0
    while (true) {
        val response = request(url, headers)
        attempt += 1
        if (response.status in 200..299 || !isTransientTraktWatchedStatus(response.status) || attempt >= TRAKT_GET_MAX_ATTEMPTS) {
            return response
        }
        sleep(
            traktWatchedRetryDelayMs(
                attempt = attempt - 1,
                retryAfterSeconds = response.headers.entries
                    .firstOrNull { (name, _) -> name.equals("retry-after", ignoreCase = true) }
                    ?.value,
            ),
        )
    }
}

/** Body of a successful [traktGetWithRetry]; throws the same kind of error as the plain text GET. */
internal suspend fun traktGetText(url: String, headers: Map<String, String>): String {
    val response = traktGetWithRetry(url, headers)
    if (response.status !in 200..299) {
        throw IllegalStateException(getString(Res.string.network_request_failed_http, response.status))
    }
    if (response.body.isBlank()) {
        throw IllegalStateException(getString(Res.string.network_empty_response_body))
    }
    return response.body
}

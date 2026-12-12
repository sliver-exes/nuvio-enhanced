package com.nuvio.app.features.webresolver

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.downloads.startsLikeHtmlDocument
import kotlinx.coroutines.withTimeoutOrNull

/** How many leading bytes of a source the landing page probe reads. */
internal const val LANDING_PROBE_BYTES = 1024

private const val LANDING_PROBE_TIMEOUT_MS = 6_000L

/**
 * True for a content type that names a web page. JSON and plain text are not landing pages: a page
 * with a button to press is always HTML, and an error reply in JSON has nothing to open.
 */
internal fun isLandingPageContentType(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    return type == "text/html" || type == "application/xhtml+xml"
}

/**
 * True when a source answered with a web page a person has to click through instead of media.
 * [firstBytes] is the start of the body, or null when it was not read. A page body decides alone,
 * since some hosts label a page octet-stream; otherwise the content type does.
 */
internal fun isLandingPageResponse(contentType: String?, firstBytes: ByteArray?): Boolean {
    if (firstBytes != null && firstBytes.isNotEmpty() && startsLikeHtmlDocument(firstBytes)) return true
    return isLandingPageContentType(contentType)
}

/**
 * Asks [url] for its first bytes with the headers playback would send, and tells whether it is a
 * landing page. Both engines call this after a source-format failure (ExoPlayer
 * UnrecognizedInputFormat, mpv unknown format), so one check serves them and the downloader alike.
 * Any network failure counts as "not a landing page" and leaves the normal error in place.
 */
internal suspend fun probeLandingPage(url: String, headers: Map<String, String>): Boolean {
    if (!isHttpUrl(url) || isLoopbackUrl(url)) return false
    val response = runCatching {
        withTimeoutOrNull(LANDING_PROBE_TIMEOUT_MS) {
            httpRequestRaw(
                method = "GET",
                url = url,
                headers = headers.withoutHeader("Range") + ("Range" to "bytes=0-${LANDING_PROBE_BYTES - 1}"),
                body = "",
                maxResponseBodyBytes = LANDING_PROBE_BYTES,
            )
        }
    }.getOrNull() ?: return false
    if (response.status !in 200..299) return false
    return isLandingPageResponse(response.headers["content-type"], response.bodyBytes)
}

private fun Map<String, String>.withoutHeader(name: String): Map<String, String> =
    filterKeys { !it.equals(name, ignoreCase = true) }

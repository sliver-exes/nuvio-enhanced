package com.nuvio.app.features.browser

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.webresolver.captureHeaders
import com.nuvio.app.features.webresolver.contentDispositionFileName
import com.nuvio.app.features.webresolver.genericBinaryMimeTypes
import com.nuvio.app.features.webresolver.hasArchiveFileName
import com.nuvio.app.features.webresolver.hasMediaFileName
import com.nuvio.app.features.webresolver.isAdHost
import com.nuvio.app.features.webresolver.isHttpUrl
import com.nuvio.app.features.webresolver.isLandingPageResponse
import com.nuvio.app.features.webresolver.isMediaReply
import com.nuvio.app.features.webresolver.mediaMimeTypes
import com.nuvio.app.features.webresolver.parseDomScan
import com.nuvio.app.features.webresolver.rankCandidateUrls
import com.nuvio.app.features.webresolver.urlHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** What a probed link is, as far as Play is concerned. */
internal enum class MirrorKind { Video, Manifest, Archive, Other }

/**
 * One candidate link after probing. [alive] is false for a link that did not answer, answered an error, or
 * turned out to be a web page; [deadReason] says which (short, for the grey row). [supportsRange] is true only
 * when the server answered a Range request with 206: an archive streams only then. [headers] are what a
 * request for [url] must send (page cookies, user agent and Referer included).
 */
internal data class ProbedMirror(
    val url: String,
    val headers: Map<String, String>,
    val alive: Boolean,
    val deadReason: String? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val fileName: String = "",
    val host: String = "",
    val supportsRange: Boolean = false,
    val kind: MirrorKind = MirrorKind.Other,
)

/** One reply of [MirrorProbeHttp]: final address after redirects, lower-case header names, the start of the body. */
internal class MirrorReply(
    val status: Int,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/** The probe's one network call, so a test can use the real client against a local server or a stub. */
internal fun interface MirrorProbeHttp {
    /** [method] is HEAD or GET; a GET carries [range] ("bytes=0-0") and reads at most [maxBytes] of the body. */
    suspend fun request(method: String, url: String, headers: Map<String, String>, range: String?, maxBytes: Int): MirrorReply?
}

private const val PEEK_BYTES = 512
private const val PROBE_TIMEOUT_MS = 6_000L

/** The app's shared client, following redirects. A network error gives null; cancellation propagates. */
internal val platformMirrorProbeHttp = MirrorProbeHttp { method, url, headers, range, maxBytes ->
    try {
        val response = httpRequestRaw(
            method = method,
            url = url,
            headers = headers.filterKeys { !it.equals("Range", ignoreCase = true) } +
                (if (range != null) mapOf("Range" to range) else emptyMap()),
            body = "",
            maxResponseBodyBytes = maxBytes,
        )
        MirrorReply(response.status, response.url, response.headers, response.bodyBytes)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }
}

/** Most links one page scan keeps; probing is sequential, so this bounds the wait. */
internal const val MAX_MIRROR_CANDIDATES = 24

/**
 * The links a page scan ([com.nuvio.app.features.webresolver.DOM_SCAN_SCRIPT] result) offers as files, best first:
 * video elements, media and archive links, download-looking links. No network. Ad hosts are left out.
 */
internal fun mirrorCandidatesFromScan(scan: String?, pageUrl: String): List<String> =
    rankCandidateUrls(
        refs = parseDomScan(scan).filterNot { isAdHost(it.value) },
        pageUrl = pageUrl,
        limit = MAX_MIRROR_CANDIDATES,
        acceptArchives = true,
    )

/** File name from a Content-Disposition header, else the last path segment of [url] (percent-decoded). */
internal fun mirrorFileName(contentDisposition: String?, url: String): String {
    contentDispositionFileName(contentDisposition)?.let { return percentDecode(it).substringAfterLast('/').substringAfterLast('\\') }
    val segment = url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
    return percentDecode(segment)
}

private fun percentDecode(text: String): String {
    if ('%' !in text) return text
    val bytes = ArrayList<Byte>()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val hex = if (c == '%' && i + 2 < text.length + 1 && i + 3 <= text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
        if (hex != null) {
            bytes += hex.toByte()
            i += 3
        } else {
            c.toString().encodeToByteArray().forEach { bytes += it }
            i++
        }
    }
    return bytes.toByteArray().decodeToString()
}

private fun Map<String, String>.int64(name: String): Long? = this[name]?.trim()?.toLongOrNull()?.takeIf { it >= 0L }

/** Total size of the file: Content-Range's total on a 206, else Content-Length of a full answer. */
private fun totalSize(reply: MirrorReply): Long? {
    reply.headers["content-range"]?.substringAfter('/', "")?.trim()?.toLongOrNull()?.let { return it }
    return if (reply.status == 206) null else reply.headers.int64("content-length")
}

private fun baseType(contentType: String?): String = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

private val archiveMimes = setOf(
    "application/zip", "application/x-zip-compressed", "application/x-rar-compressed", "application/vnd.rar",
    "application/x-7z-compressed",
)

private fun kindOf(type: String, name: String, url: String): MirrorKind = when {
    type == "application/vnd.apple.mpegurl" || type == "application/x-mpegurl" || type == "application/dash+xml" ||
        name.substringAfterLast('.', "").lowercase().let { it == "m3u8" || it == "mpd" } -> MirrorKind.Manifest
    type.startsWith("video/") || type.startsWith("audio/") || type in mediaMimeTypes || hasMediaFileName(name) ||
        (type in genericBinaryMimeTypes && hasMediaFileName(url)) -> MirrorKind.Video
    hasArchiveFileName(name) || type in archiveMimes -> MirrorKind.Archive
    else -> MirrorKind.Other
}

/**
 * Asks one candidate whether it is a file: HEAD first (size, type, name), then a one-byte Range GET
 * (does it answer 206, and is it a page labelled as a binary). HEAD refused (405, 403, no answer) falls
 * back to the Range GET alone. A link counts only when it answers 2xx, is not a web page and is a video,
 * a manifest or an archive.
 */
internal suspend fun probeMirror(
    candidate: String,
    headers: Map<String, String>,
    http: MirrorProbeHttp,
    timeoutMs: Long = PROBE_TIMEOUT_MS,
): ProbedMirror {
    val host = urlHost(candidate).orEmpty()
    fun dead(reason: String) = ProbedMirror(
        url = candidate, headers = headers, alive = false, deadReason = reason,
        fileName = mirrorFileName(null, candidate), host = host,
    )

    suspend fun call(method: String, range: String?, maxBytes: Int): MirrorReply? = try {
        withTimeout(timeoutMs) { http.request(method, candidate, headers, range, maxBytes) }
    } catch (timeout: TimeoutCancellationException) {
        null
    }

    val head = call("HEAD", null, 1)?.takeIf { it.status in 200..299 }
    val ranged = call("GET", "bytes=0-0", PEEK_BYTES)
    if (head == null && ranged == null) return dead("no answer")
    if (ranged != null && ranged.status !in 200..299 && head == null) return dead("HTTP ${ranged.status}")

    val good = ranged?.takeIf { it.status in 200..299 }
    val supportsRange = good?.status == 206 && good.headers["content-range"]?.startsWith("bytes", ignoreCase = true) == true
    val primary = head ?: good!!
    val type = baseType(primary.headers["content-type"] ?: good?.headers?.get("content-type"))
    val disposition = primary.headers["content-disposition"] ?: good?.headers?.get("content-disposition")
    val finalUrl = (good ?: primary).url
    val name = mirrorFileName(disposition, finalUrl).ifBlank { mirrorFileName(null, candidate) }
    val size = (good?.let(::totalSize)) ?: totalSize(primary)

    val body = good?.body ?: ByteArray(0)
    if (isLandingPageResponse(type, body)) return dead("web page")
    // One byte of a page labelled as a binary: a '<' where no video or archive container starts.
    val named = hasMediaFileName(name) || hasArchiveFileName(name)
    if (body.firstOrNull() == '<'.code.toByte() && !named && type !in mediaMimeTypes) return dead("web page")

    val isFile = isMediaReply(type, disposition, body) || named || type in archiveMimes
    if (!isFile) return dead("not a video or archive")
    return ProbedMirror(
        url = finalUrl,
        headers = headers,
        alive = true,
        sizeBytes = size,
        mimeType = type.ifEmpty { null },
        fileName = name,
        host = urlHost(finalUrl) ?: host,
        supportsRange = supportsRange,
        kind = kindOf(type, name, finalUrl),
    )
}

/**
 * Probes every candidate in order, one at a time (a host that rate-limits or burns one-time links sees a
 * single polite client), with the page's own request headers: User-Agent, Referer = the page, and the page's
 * cookies for the candidate's host ([cookieFor]; credentials never reach another host, see captureHeaders).
 * [onResult] gets each result as it arrives so a sheet can fill in. The result keeps the candidates' order.
 */
internal suspend fun probeAllCandidates(
    candidates: List<String>,
    pageHeaders: Map<String, String>,
    pageUrl: String,
    cookieFor: suspend (String) -> String?,
    userAgent: String?,
    http: MirrorProbeHttp,
    sourceUrl: String = pageUrl,
    headersFor: (String) -> Map<String, String>? = { null },
    onResult: (ProbedMirror) -> Unit = {},
): List<ProbedMirror> {
    val results = ArrayList<ProbedMirror>()
    for (candidate in candidates.distinct().filter { isHttpUrl(it) }) {
        val headers = headersFor(candidate)
            ?: captureHeaders(pageHeaders, userAgent, pageUrl, cookieFor(candidate), sourceUrl, candidate)
        val probed = probeMirror(candidate, headers, http)
        results += probed
        onResult(probed)
    }
    return results
}

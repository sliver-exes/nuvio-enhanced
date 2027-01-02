package com.nuvio.app.features.browser

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.webresolver.captureHeaders
import com.nuvio.app.features.webresolver.contentDispositionFileName
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.collectPageReferences
import com.nuvio.app.features.webresolver.isAdHost
import com.nuvio.app.features.webresolver.isHttpUrl
import com.nuvio.app.features.webresolver.isLandingPageResponse
import com.nuvio.app.features.webresolver.parseDomScan
import com.nuvio.app.features.webresolver.resolvePageReference
import com.nuvio.app.features.webresolver.rankCandidateUrls
import com.nuvio.app.features.webresolver.urlHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** What a probed link is, as far as Play is concerned. */
internal enum class MirrorKind { Video, Manifest, Archive, Other }

/**
 * FILE: a real GET returned 200/206 and the bytes carry a media or archive signature. PAGE: 200 HTML, which can
 * still lead to a file (never dead). DEAD: any 4xx/5xx, no answer after one retry, or bytes that are neither.
 */
internal enum class MirrorStatus { File, Page, Dead }

/**
 * One candidate link after probing. [supportsRange] is true only when the server answered the Range request with
 * 206: an archive streams only then. [headers] are what a request for [url] must send (page cookies, user agent
 * and Referer included). [viaPage] is the landing page a file was found on, if any.
 */
internal data class ProbedMirror(
    val url: String,
    val headers: Map<String, String>,
    val status: MirrorStatus,
    val deadReason: String? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val fileName: String = "",
    val host: String = "",
    val supportsRange: Boolean = false,
    val kind: MirrorKind = MirrorKind.Other,
    val viaPage: String? = null,
) {
    val alive: Boolean get() = status == MirrorStatus.File
}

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

/** The strict check reads this many bytes: Range bytes=0-65535. */
internal const val VERIFY_BYTES = 64 * 1024

private const val PAGE_READ_BYTES = 512 * 1024
private const val PROBE_TIMEOUT_MS = 6_000L

/** Most redirect hops one probe request follows. */
internal const val MAX_PROBE_REDIRECTS = 5

private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

/** True when a Cookie or Authorization sent to [from] may also go to [to]: the same host, and never https down to http. */
internal fun credentialsStay(from: String, to: String): Boolean {
    val fromHost = urlHost(from)
    if (fromHost == null || fromHost != urlHost(to)) return false
    return !(from.startsWith("https://", ignoreCase = true) && to.startsWith("http://", ignoreCase = true))
}

/**
 * Follows redirects by hand over [inner], which must NOT follow them itself. The client's own redirect handling
 * keeps a hand-set Cookie on a cross-host hop; here every hop gets its headers rebuilt with [captureHeaders]: Cookie
 * and Authorization go only to the host the request was first made to, and never again after a hop left it.
 * Gives the last answer (a 3xx with no usable Location, or after [MAX_PROBE_REDIRECTS] hops, is returned as is).
 */
internal fun redirectSafe(inner: MirrorProbeHttp): MirrorProbeHttp = MirrorProbeHttp { method, url, headers, range, maxBytes ->
    var current = url
    var hopHeaders = headers
    var leftOrigin = false
    var reply: MirrorReply? = null
    for (hop in 0..MAX_PROBE_REDIRECTS) {
        reply = inner.request(method, current, hopHeaders, range, maxBytes) ?: return@MirrorProbeHttp null
        val location = reply.headers["location"]?.takeIf { reply!!.status in REDIRECT_STATUSES && it.isNotBlank() }
        val next = location?.let { resolvePageReference(current, it) }?.takeIf { isHttpUrl(it) }
        if (next == null || hop == MAX_PROBE_REDIRECTS) break
        if (!leftOrigin && !credentialsStay(url, next)) leftOrigin = true
        hopHeaders = captureHeaders(headers, null, null, null, sourceUrl = if (leftOrigin) null else url, targetUrl = next)
        current = next
    }
    val last = reply ?: return@MirrorProbeHttp null
    MirrorReply(last.status, current, last.headers, last.body)
}

/** The app's shared client; redirects are followed by [redirectSafe]. A network error gives null; cancellation propagates. */
internal val platformMirrorProbeHttp: MirrorProbeHttp = redirectSafe { method, url, headers, range, maxBytes ->
    try {
        val response = httpRequestRaw(
            method = method,
            url = url,
            headers = headers.filterKeys { !it.equals("Range", ignoreCase = true) } +
                (if (range != null) mapOf("Range" to range) else emptyMap()),
            body = "",
            followRedirects = false,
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
internal fun totalSize(reply: MirrorReply): Long? { // fork:downloads:add-link (shared with the Add link probe)
    reply.headers["content-range"]?.substringAfter('/', "")?.trim()?.toLongOrNull()?.let { return it }
    return if (reply.status == 206) null else reply.headers.int64("content-length")
}

private fun baseType(contentType: String?): String = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

private fun ByteArray.startsWith(vararg prefix: Int, at: Int = 0): Boolean =
    size >= at + prefix.size && prefix.indices.all { this[at + it] == prefix[it].toByte() }

private fun ByteArray.hasAscii(text: String, at: Int): Boolean =
    size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }

/**
 * The kind of file the leading bytes show, or null when they match no known signature: MKV/WebM (EBML), MP4/MOV
 * (ftyp at 4), MPEG-TS (0x47 sync, again 188 bytes on), AVI (RIFF....AVI ), zip, rar, 7z, HLS (#EXTM3U), DASH (<MPD).
 */
internal fun signatureKind(bytes: ByteArray): MirrorKind? = when {
    bytes.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> MirrorKind.Video
    bytes.hasAscii("ftyp", 4) -> MirrorKind.Video
    bytes.hasAscii("RIFF", 0) && bytes.hasAscii("AVI ", 8) -> MirrorKind.Video
    bytes.size > 188 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte() -> MirrorKind.Video
    bytes.size > 196 && bytes[4] == 0x47.toByte() && bytes[196] == 0x47.toByte() -> MirrorKind.Video
    bytes.startsWith(0x50, 0x4B, 0x03, 0x04) -> MirrorKind.Archive
    bytes.hasAscii("Rar!", 0) && bytes.startsWith(0x1A, 0x07, at = 4) -> MirrorKind.Archive
    bytes.startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> MirrorKind.Archive
    bytes.hasAscii("#EXTM3U", 0) -> MirrorKind.Manifest
    bytes.take(4096).toByteArray().decodeToString().let { "<MPD" in it && !it.contains("<html", ignoreCase = true) } -> MirrorKind.Manifest
    else -> null
}

internal fun isPageReply(type: String, body: ByteArray): Boolean = isLandingPageResponse(type, body) || type.startsWith("text/")

/**
 * The strict check of one link: a real GET with Range bytes=0-65535 (HEAD is never enough). A transport failure
 * or timeout is retried once. 200/206 with a file signature in the bytes is a FILE; 200/206 HTML is a PAGE; every
 * other answer (4xx, 5xx, JSON, bytes of no known type, no answer) is DEAD.
 */
internal suspend fun probeMirror(
    candidate: String,
    headers: Map<String, String>,
    http: MirrorProbeHttp,
    timeoutMs: Long = PROBE_TIMEOUT_MS,
): ProbedMirror {
    val host = urlHost(candidate).orEmpty()
    fun dead(reason: String) = ProbedMirror(
        url = candidate, headers = headers, status = MirrorStatus.Dead, deadReason = reason,
        fileName = mirrorFileName(null, candidate), host = host,
    )

    var reply: MirrorReply? = null
    for (attempt in 0..1) {
        reply = try {
            withTimeout(timeoutMs) { http.request("GET", candidate, headers, "bytes=0-${VERIFY_BYTES - 1}", VERIFY_BYTES) }
        } catch (timeout: TimeoutCancellationException) {
            null
        }
        if (reply != null) break
    }
    val got = reply ?: return dead("no answer")
    if (got.status !in 200..299 || got.status == 204) return dead("HTTP ${got.status}")

    val type = baseType(got.headers["content-type"])
    val disposition = got.headers["content-disposition"]
    val finalUrl = got.url
    // Play and Download use this pair: a redirect that left the first host (or dropped to http) takes no credentials along.
    val finalHeaders = if (credentialsStay(candidate, finalUrl)) headers else captureHeaders(headers, null, null, null)
    val name = mirrorFileName(disposition, finalUrl).ifBlank { mirrorFileName(null, candidate) }
    val kind = signatureKind(got.body)
    if (kind == null) {
        return if (isPageReply(type, got.body)) {
            ProbedMirror(url = finalUrl, headers = finalHeaders, status = MirrorStatus.Page, fileName = name, host = urlHost(finalUrl) ?: host)
        } else {
            dead("not a video or archive")
        }
    }
    return ProbedMirror(
        url = finalUrl,
        headers = finalHeaders,
        status = MirrorStatus.File,
        sizeBytes = totalSize(got),
        mimeType = type.ifEmpty { null },
        fileName = name,
        host = urlHost(finalUrl) ?: host,
        supportsRange = got.status == 206 && got.headers["content-range"]?.startsWith("bytes", ignoreCase = true) == true,
        kind = kind,
    )
}

/** Best first: a verified video or manifest before an archive, then the larger file. */
internal fun List<ProbedMirror>.rankedFiles(): List<ProbedMirror> =
    filter { it.status == MirrorStatus.File }
        .sortedWith(compareBy<ProbedMirror> { if (it.kind == MirrorKind.Archive) 1 else 0 }.thenByDescending { it.sizeBytes ?: 0L })

/**
 * Opens a PAGE link and looks for files inside by the existing landing-page route: the page's own links
 * (rankCandidateUrls, as the HTTP tier does), each strictly checked with the page as Referer; when the page has
 * none, the optional [hiddenTier] (the hidden web view) gets one try. Returns the files found, or an empty list
 * together with whether the page still needs the person ([needsPerson]: no link was found, or a link is itself a page).
 */
internal class PageOutcome(val files: List<ProbedMirror>, val needsPerson: Boolean)

internal suspend fun resolvePageMirror(
    page: ProbedMirror,
    pageHeaders: Map<String, String>,
    cookieFor: suspend (String) -> String?,
    userAgent: String?,
    http: MirrorProbeHttp,
    hiddenTier: (suspend (String, Map<String, String>) -> WebResolverCapture?)? = null,
): PageOutcome {
    val reply = try {
        withTimeout(PROBE_TIMEOUT_MS) { http.request("GET", page.url, page.headers, "bytes=0-${PAGE_READ_BYTES - 1}", PAGE_READ_BYTES) }
    } catch (timeout: TimeoutCancellationException) {
        null
    }
    val html = reply?.takeIf { it.status in 200..299 }?.body?.decodeToString().orEmpty()
    val candidates = rankCandidateUrls(collectPageReferences(html), page.url, limit = MAX_PAGE_LINKS, acceptArchives = true)
        .filterNot { isAdHost(it) }
    val checked = ArrayList<ProbedMirror>()
    for (link in candidates) {
        val headers = captureHeaders(page.headers.filterKeys { !it.equals("Referer", ignoreCase = true) }, null, page.url, cookieFor(link), page.url, link)
        checked += probeMirror(link, headers, http).let { if (it.status == MirrorStatus.File) it.copy(viaPage = page.url) else it }
    }
    var files = checked.filter { it.status == MirrorStatus.File }
    if (files.isEmpty() && candidates.isEmpty() && hiddenTier != null) {
        val capture = runCatching { hiddenTier(page.url, page.headers) }.getOrNull()
        if (capture != null) {
            val verified = probeMirror(capture.url, capture.headers, http)
            if (verified.status == MirrorStatus.File) files = listOf(verified.copy(viaPage = page.url))
        }
    }
    // A page whose every link failed (403, 404...) has nothing to offer; a page with no link, or a link that is
    // itself a page, needs the person (a button, a countdown, a captcha).
    val needsPerson = files.isEmpty() && (candidates.isEmpty() || checked.any { it.status == MirrorStatus.Page })
    return PageOutcome(files, needsPerson)
}

private const val MAX_PAGE_LINKS = 8

/**
 * Probes every candidate in order, one at a time, with the page's own request headers: User-Agent, Referer = the
 * page, and the page's cookies for the candidate's host ([cookieFor]; credentials never reach another host, see
 * captureHeaders). A PAGE answer goes through [resolvePageMirror]; the files found there replace it. Dead links
 * are dropped from the result. A page that needs the person stays as a PAGE row ("Open page"). [onResult] gets
 * each kept row as it arrives. Order follows the candidates.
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
    hiddenTier: (suspend (String, Map<String, String>) -> WebResolverCapture?)? = null,
    onResult: (ProbedMirror) -> Unit = {},
): List<ProbedMirror> {
    val results = ArrayList<ProbedMirror>()
    fun keep(mirror: ProbedMirror) {
        if (results.any { it.url == mirror.url }) return
        results += mirror
        onResult(mirror)
    }
    for (candidate in candidates.distinct().filter { isHttpUrl(it) }) {
        val headers = headersFor(candidate)
            ?: captureHeaders(pageHeaders, userAgent, pageUrl, cookieFor(candidate), sourceUrl, candidate)
        val probed = probeMirror(candidate, headers, http)
        when (probed.status) {
            MirrorStatus.File -> keep(probed)
            MirrorStatus.Dead -> Unit
            MirrorStatus.Page -> {
                val outcome = resolvePageMirror(probed, pageHeaders, cookieFor, userAgent, http, hiddenTier)
                outcome.files.forEach(::keep)
                if (outcome.needsPerson) keep(probed)
            }
        }
    }
    return results
}

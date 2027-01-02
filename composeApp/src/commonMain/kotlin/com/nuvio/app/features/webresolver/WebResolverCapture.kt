package com.nuvio.app.features.webresolver

import com.nuvio.app.features.browser.AdBlockList

/** A page to open so the person can reach the real file, with the headers the source was asked with. */
internal data class WebResolverRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** True for the downloader: .zip/.rar/.7z files count as the file too (the player cannot play them). */
    val acceptArchives: Boolean = false,
    /** Set for the general browser: its own request blocking, popup rules and no auto-close apply. */
    val browser: Boolean = false,
    /** The ad host list a [browser] page blocks requests with; null leaves ad blocking off. */
    val adBlock: AdBlockList? = null,
)

/** A failed source that turned out to be a web page: [message] is the error to show if the person declines. */
internal data class WebResolverOffer(
    val request: WebResolverRequest,
    val message: String?,
    val browserOpen: Boolean = false,
)

/** The file the page led to: its address and the headers a request for it needs. */
internal data class WebResolverCapture(
    val url: String,
    val headers: Map<String, String>,
    /** Size the response announced (Content-Length), null when unknown. */
    val sizeBytes: Long? = null,
    /** File name from Content-Disposition, null when the response named none. */
    val fileName: String? = null,
    /** True for a link a popup asked for: it joins the browser's candidates without opening the file dialog. */
    val silent: Boolean = false,
)

/** What a web view knows about a navigation response when it has to decide whether it is the file. */
internal data class WebNavigationResponse(
    val url: String,
    val mimeType: String?,
    val contentDisposition: String? = null,
    /** False when the platform web view could render this type itself (iOS canShowMIMEType). */
    val canRender: Boolean = true,
    /** False for a response loaded by a sub-frame (an ad or embed iframe) instead of the page itself. */
    val isMainFrame: Boolean = true,
    /** True when the platform already treats the response as a download (Android DownloadListener). */
    val isDownload: Boolean = false,
    /** See [WebResolverRequest.acceptArchives]. */
    val acceptArchives: Boolean = false,
)

internal fun isHttpUrl(url: String): Boolean {
    val scheme = url.substringBefore(':', "").lowercase()
    return (scheme == "http" || scheme == "https") && url.substringAfter("://", "").isNotBlank()
}

/** True for the on-device servers (torrent engine, local files) that never serve a landing page. */
internal fun isLoopbackUrl(url: String): Boolean {
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@')
        .substringBefore(':').lowercase()
    return host == "localhost" || host == "127.0.0.1" || host == "[::1]"
}

/** The in-app page view loads web pages only; intent:, market:, file: and the like are blocked. */
internal fun isAllowedWebUrl(url: String): Boolean = isHttpUrl(url)

private val mediaExtensions = setOf(
    "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "3gp", "ogv", "m3u8", "mpd",
)

private val archiveExtensions = setOf("zip", "rar", "7z")

/** True when [nameOrUrl] ends in an archive extension (zip, rar, 7z). */
internal fun hasArchiveFileName(nameOrUrl: String?): Boolean {
    val name = nameOrUrl?.substringBefore('#')?.substringBefore('?')?.trimEnd('/', '"', ' ').orEmpty()
    return name.substringAfterLast('.', "").lowercase() in archiveExtensions
}

internal val mediaMimeTypes = setOf(
    "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml", "application/x-matroska",
)

private val archiveMimeTypes = setOf(
    "application/zip", "application/x-zip-compressed", "application/x-rar-compressed", "application/vnd.rar",
    "application/x-7z-compressed",
)

internal val genericBinaryMimeTypes = setOf("application/octet-stream", "binary/octet-stream", "application/force-download")

/** True when the path of [nameOrUrl] (a URL or a Content-Disposition file name) ends in a video container. */
internal fun hasMediaFileName(nameOrUrl: String?): Boolean {
    val name = nameOrUrl?.substringBefore('#')?.substringBefore('?')?.trimEnd('/', '"', ' ').orEmpty()
    val extension = name.substringAfterLast('.', "").lowercase()
    return extension in mediaExtensions
}

/** The file name a Content-Disposition header names, or null. */
internal fun contentDispositionFileName(contentDisposition: String?): String? {
    val header = contentDisposition ?: return null
    val star = Regex("""filename\*\s*=\s*[^']*'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
    val plain = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
    return (star ?: plain)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun String?.baseMimeType(): String = this?.substringBefore(';')?.trim()?.lowercase().orEmpty()

/**
 * Decides whether a navigation response is the file the person came for, so the web view should stop
 * loading it and hand its address back. A video or audio type, a streaming manifest, a download
 * (attachment), a binary named like a video, or any type the web view cannot show itself all count.
 * A web page (html) never does: that is another click-through step.
 * A sub-frame response counts only when it is a real download (attachment); inline video in an
 * iframe is an embedded player or an ad and is left to load.
 */
internal fun shouldCaptureResponse(response: WebNavigationResponse): Boolean {
    val type = response.mimeType.baseMimeType()
    if (isLandingPageContentType(type)) return false
    val isAttachment = response.isDownload ||
        response.contentDisposition?.trimStart()?.startsWith("attachment", ignoreCase = true) == true
    if (!response.isMainFrame) return isAttachment
    if (type.startsWith("video/") || type.startsWith("audio/") || type in mediaMimeTypes) return true
    if (isAttachment) return true
    if (response.acceptArchives && type in archiveMimeTypes) return true
    if (type in genericBinaryMimeTypes || type.isEmpty()) {
        val fileName = contentDispositionFileName(response.contentDisposition)
        return hasMediaFileName(fileName) || hasMediaFileName(response.url) || !response.canRender ||
            (response.acceptArchives && (hasArchiveFileName(fileName) || hasArchiveFileName(response.url)))
    }
    return !response.canRender
}

/**
 * Cookie header value for a request to [host] from cookies the web view stores as (domain, name, value).
 * A cookie applies when its domain equals the host or is a parent domain of it.
 */
internal fun cookieHeaderFor(host: String, cookies: List<Triple<String, String, String>>): String? {
    val normalizedHost = host.lowercase()
    val matching = cookies.filter { (domain, _, _) ->
        val base = domain.lowercase().trimStart('.')
        base.isNotEmpty() && (normalizedHost == base || normalizedHost.endsWith(".$base"))
    }
    if (matching.isEmpty()) return null
    return matching.joinToString("; ") { (_, name, value) -> "$name=$value" }
}

/** Headers that identify the person to one server; they must never reach another host. */
private val CREDENTIAL_HEADERS = setOf("authorization", "proxy-authorization", "cookie")

/** Lower-cased host of an http(s) address, or null when it has none. */
internal fun urlHost(url: String?): String? {
    val afterScheme = url?.trim()?.substringAfter("://", "")?.takeIf { it.isNotEmpty() } ?: return null
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@')
    val host = if (authority.startsWith("[")) {
        authority.substringBefore(']').trimStart('[')
    } else {
        authority.substringBefore(':')
    }
    return host.trim().trimEnd('.').lowercase().takeIf { it.isNotEmpty() }
}

/**
 * Headers for fetching a captured file: the page's own request headers first, then what the web view
 * itself would send (user agent, the page as Referer, the session cookies) without overriding them.
 * When [sourceUrl] and [targetUrl] name different hosts, the source's Authorization and Cookie headers
 * stay behind; User-Agent, Referer, Origin and other headers still go along.
 */
internal fun captureHeaders(
    pageHeaders: Map<String, String>,
    userAgent: String?,
    referer: String?,
    cookie: String?,
    sourceUrl: String? = null,
    targetUrl: String? = null,
): Map<String, String> {
    val sourceHost = urlHost(sourceUrl)
    val targetHost = urlHost(targetUrl)
    val dropCredentials = sourceHost == null || targetHost == null || sourceHost != targetHost
    val result = LinkedHashMap<String, String>()
    pageHeaders.forEach { (key, value) ->
        if (key.isBlank() || value.isBlank()) return@forEach
        if (dropCredentials && key.trim().lowercase() in CREDENTIAL_HEADERS) return@forEach
        result[key] = value
    }
    fun putIfAbsent(name: String, value: String?) {
        if (value.isNullOrBlank()) return
        if (result.keys.none { it.equals(name, ignoreCase = true) }) result[name] = value
    }
    putIfAbsent("User-Agent", userAgent)
    putIfAbsent("Referer", referer)
    putIfAbsent("Cookie", cookie)
    return result
}

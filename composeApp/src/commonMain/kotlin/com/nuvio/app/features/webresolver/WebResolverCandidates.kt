package com.nuvio.app.features.webresolver

/** At most this many candidate links of one page are probed. */
internal const val MAX_RESOLVER_CANDIDATES = 5

/** A link found in a page. [isMediaElement] is true for a video or source element, whatever its address looks like. */
internal data class CandidateRef(val value: String, val isMediaElement: Boolean = false)

private val attributeRegex = Regex(
    """\b(?:href|src|data-[\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""",
    RegexOption.IGNORE_CASE,
)

private val scriptStringRegex = Regex("""["']((?:https?:)?(?:\\?/){2}[^"'\s<>]+)["']""", RegexOption.IGNORE_CASE)

private val assetExtensions = setOf(
    "js", "mjs", "css", "map", "json", "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp",
    "woff", "woff2", "ttf", "otf", "eot", "html", "htm", "php", "txt", "xml",
)

private val downloadLikeRegex = Regex("""download|/dl/|[?&]dl=|get_?file|/file/|attachment""", RegexOption.IGNORE_CASE)

private fun String.unescapePageText(): String = this
    .replace("\\/", "/")
    .replace("\\u0026", "&")
    .replace("\\u002F", "/")
    .replace("&amp;", "&")
    .trim()

private fun String.pathExtension(): String =
    substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()

/**
 * Resolves [reference] (as written in a page) against the page address [base]. Returns null for
 * anything that is not an http(s) address: javascript:, data:, blob:, mailto:, fragments.
 */
internal fun resolvePageReference(base: String, reference: String): String? {
    val ref = reference.trim()
    if (ref.isEmpty() || ref.startsWith("#")) return null
    val scheme = base.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    val afterScheme = base.substringAfter("://")
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val origin = "$scheme://$authority"
    val basePath = afterScheme.substring(authority.length).substringBefore('#')
    val resolved = when {
        ref.startsWith("//") -> "$scheme:$ref"
        Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(ref) -> ref
        ref.startsWith("/") -> origin + ref
        ref.startsWith("?") -> origin + basePath.substringBefore('?') + ref
        else -> {
            val directory = basePath.substringBefore('?').substringBeforeLast('/', "")
            origin + normalizeDotSegments("$directory/$ref")
        }
    }
    return resolved.substringBefore('#').takeIf { isHttpUrl(it) }
}

private fun normalizeDotSegments(path: String): String {
    val query = path.indexOf('?').let { if (it >= 0) path.substring(it) else "" }
    val segments = path.substringBefore('?').split('/')
    val out = ArrayList<String>()
    segments.forEachIndexed { index, segment ->
        when (segment) {
            "." -> Unit
            ".." -> if (out.size > 1) out.removeAt(out.lastIndex)
            else -> if (segment.isNotEmpty() || index == segments.lastIndex || out.isEmpty()) out.add(segment)
        }
    }
    return out.joinToString("/") + query
}

/** Every link the page's markup and scripts spell out: href, src and data-* attributes, then script string literals. */
internal fun collectPageReferences(html: String): List<CandidateRef> {
    val refs = ArrayList<CandidateRef>()
    attributeRegex.findAll(html).forEach { match ->
        val value = (match.groups[1]?.value ?: match.groups[2]?.value).orEmpty().unescapePageText()
        if (value.isNotEmpty()) refs += CandidateRef(value)
    }
    scriptStringRegex.findAll(html).forEach { match ->
        refs += CandidateRef(match.groupValues[1].unescapePageText())
    }
    return refs
}

private fun isDownloadLike(url: String): Boolean = downloadLikeRegex.containsMatchIn(url)

/**
 * Picks the links worth probing, best first, at most [limit]: a video or source element's address, a
 * link to a media file (by extension), then a download-looking link. Equal ranks keep page order.
 * Addresses that equal the page itself, repeat, or point at plain assets and pages are dropped.
 */
internal fun rankCandidateUrls(
    refs: List<CandidateRef>,
    pageUrl: String,
    limit: Int = MAX_RESOLVER_CANDIDATES,
): List<String> {
    val seen = LinkedHashSet<String>()
    val ranked = ArrayList<Pair<Int, String>>()
    for (ref in refs) {
        val url = resolvePageReference(pageUrl, ref.value) ?: continue
        if (url == pageUrl.substringBefore('#') || !seen.add(url)) continue
        val extension = url.pathExtension()
        val rank = when {
            ref.isMediaElement -> 0
            hasMediaFileName(url) -> 1
            extension in assetExtensions -> continue
            isDownloadLike(url) -> 2
            else -> continue
        }
        ranked += rank to url
    }
    return ranked.sortedBy { it.first }.take(limit).map { it.second }
}

/** Candidate links of an HTML page body, best first; see [rankCandidateUrls]. */
internal fun extractCandidateUrls(html: String, pageUrl: String): List<String> =
    rankCandidateUrls(collectPageReferences(html), pageUrl)

/**
 * Script a hidden page view runs every second: video and source addresses (prefixed "V") and link
 * addresses ("A"), one per line, already absolute.
 */
internal const val DOM_SCAN_SCRIPT =
    "(function(){var o=[];" +
        "document.querySelectorAll('video[src],video source[src],audio source[src]').forEach(function(e){if(e.src)o.push('V\\t'+e.src);});" +
        "document.querySelectorAll('a[href]').forEach(function(e){if(e.href)o.push('A\\t'+e.href);});" +
        "return o.join('\\n');})()"

/** Reads the text [DOM_SCAN_SCRIPT] returned back into candidate links. */
internal fun parseDomScan(result: String?): List<CandidateRef> =
    result.orEmpty().lineSequence().mapNotNull { line ->
        val kind = line.substringBefore('\t', "")
        val value = line.substringAfter('\t', "")
        if (value.isBlank()) null else CandidateRef(value, isMediaElement = kind == "V")
    }.toList()

/**
 * True when a probe reply is a file and not a page: video or audio, a manifest, a generic binary or
 * an attachment. [firstBytes] guards against a page labelled octet-stream.
 */
internal fun isMediaReply(contentType: String?, contentDisposition: String?, firstBytes: ByteArray?): Boolean {
    if (isLandingPageResponse(contentType, firstBytes)) return false
    val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (contentDisposition?.trimStart()?.startsWith("attachment", ignoreCase = true) == true) return true
    return type.startsWith("video/") || type.startsWith("audio/") || type in mediaMimeTypes ||
        type in genericBinaryMimeTypes
}

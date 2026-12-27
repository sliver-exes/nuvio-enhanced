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
    acceptArchives: Boolean = false,
): List<String> {
    val seen = LinkedHashSet<String>()
    val ranked = ArrayList<Pair<Int, String>>()
    for (ref in refs) {
        val url = resolvePageReference(pageUrl, ref.value) ?: continue
        if (url == pageUrl.substringBefore('#') || !seen.add(url)) continue
        val extension = url.pathExtension()
        val rank = when {
            ref.isMediaElement -> 0
            hasMediaFileName(url) || (acceptArchives && hasArchiveFileName(url)) -> 1
            extension in assetExtensions -> continue
            isDownloadLike(url) -> 2
            else -> continue
        }
        ranked += rank to url
    }
    return ranked.sortedBy { it.first }.take(limit).map { it.second }
}

/** Candidate links of an HTML page body, best first; see [rankCandidateUrls]. */
internal fun extractCandidateUrls(html: String, pageUrl: String, acceptArchives: Boolean = false): List<String> =
    rankCandidateUrls(collectPageReferences(html), pageUrl, acceptArchives = acceptArchives)

/**
 * Script a page view runs every second, one line per fact, addresses already absolute:
 * "V" a video or source element's current address, "A" a link, "R\t<initiatorType>\t<address>" an
 * address the page already requested (resource timing: a player's m3u8 or mp4), "T" the title, and
 * "F\t<vendor>\t<w>\t<h>\t<visible>\t<badge>" for each captcha frame (vendor hcaptcha, recaptcha or
 * turnstile; badge 1 inside reCAPTCHA's corner badge) and "X" when the body text asks to verify a human.
 * [isBlockingChallenge] decides from these lines.
 */
internal const val DOM_SCAN_SCRIPT =
    "(function(){var o=[];" +
        "document.querySelectorAll('video,video source,audio source').forEach(function(e){var u=e.currentSrc||e.src;if(u)o.push('V\\t'+u);});" +
        "document.querySelectorAll('a[href]').forEach(function(e){if(e.href)o.push('A\\t'+e.href);});" +
        "try{performance.getEntriesByType('resource').slice(-300).forEach(function(e){o.push('R\\t'+e.initiatorType+'\\t'+e.name);});}catch(x){}" +
        "o.push('T\\t'+document.title);" +
        "document.querySelectorAll('iframe').forEach(function(e){var s=e.src||'';" +
        "var v=/hcaptcha/i.test(s)?'hcaptcha':/recaptcha/i.test(s)?'recaptcha':/challenges\\.cloudflare/i.test(s)?'turnstile':'';" +
        "if(!v)return;var r=e.getBoundingClientRect(),c=getComputedStyle(e);" +
        "var vis=c.display!=='none'&&c.visibility!=='hidden'&&c.opacity!=='0'?1:0;" +
        "o.push('F\\t'+v+'\\t'+Math.round(r.width)+'\\t'+Math.round(r.height)+'\\t'+vis+'\\t'+(e.closest('.grecaptcha-badge')?1:0));});" +
        "try{if(/verify you are human|complete the action below/i.test(document.body.innerText.slice(0,4000)))o.push('X\\t1');}catch(x){}" +
        "return o.join('\\n');})()"

/** Reads the text [DOM_SCAN_SCRIPT] returned back into candidate links (video, link and requested-address lines). */
internal fun parseDomScan(result: String?): List<CandidateRef> =
    result.orEmpty().lineSequence().mapNotNull { line ->
        val kind = line.substringBefore('\t', "")
        val value = if (kind == "R") line.substringAfterLast('\t', "") else line.substringAfter('\t', "")
        if (value.isBlank() || (kind != "V" && kind != "A" && kind != "R")) null else CandidateRef(value, isMediaElement = kind == "V")
    }.toList()

/** Smallest frame that can hold a checkbox or a challenge; the invisible reCAPTCHA badge frame is smaller or in a badge. */
private const val MIN_CHALLENGE_WIDTH = 100
private const val MIN_CHALLENGE_HEIGHT = 50

/**
 * True only for a bot check a person has to act on: a visible captcha frame of real size outside
 * reCAPTCHA's corner badge, or Cloudflare's interactive page (it asks to verify a human). An invisible
 * reCAPTCHA v3 badge, a hidden frame and Cloudflare's self-passing "Just a moment" page are not blocking:
 * the hidden view keeps waiting for them.
 */
internal fun isBlockingChallenge(scan: String?): Boolean =
    scan.orEmpty().lineSequence().any { line ->
        val parts = line.split('\t')
        when (parts.firstOrNull()) {
            "X" -> true
            "F" -> parts.size >= 6 &&
                (parts[2].toIntOrNull() ?: 0) >= MIN_CHALLENGE_WIDTH &&
                (parts[3].toIntOrNull() ?: 0) >= MIN_CHALLENGE_HEIGHT &&
                parts[4] == "1" && parts[5] != "1"
            else -> false
        }
    }

/**
 * The file the page itself already loaded, without requesting anything: a video element's current
 * address, else a requested address that names a media file (or archive when [acceptArchives]) and was
 * loaded as media, xhr, fetch or video. Links are not candidates here: opening one can use up a
 * one-time download link. Null when there is none yet.
 */
internal fun pageLoadedFileUrl(scan: String?, pageUrl: String, acceptArchives: Boolean = false): String? {
    var requested: String? = null
    for (line in scan.orEmpty().lineSequence()) {
        val kind = line.substringBefore('\t', "")
        if (kind == "V") {
            resolvePageReference(pageUrl, line.substringAfter('\t', "").trim())?.let { return it }
        } else if (kind == "R" && requested == null) {
            val parts = line.split('\t')
            if (parts.size < 3 || parts[1] !in loadedKinds) continue
            val url = resolvePageReference(pageUrl, parts[2]) ?: continue
            if (hasMediaFileName(url) || (acceptArchives && hasArchiveFileName(url))) requested = url
        }
    }
    return requested
}

private val loadedKinds = setOf("media", "video", "audio", "xmlhttprequest", "fetch", "other")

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

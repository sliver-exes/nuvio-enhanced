package com.nuvio.app.features.browser

import com.nuvio.app.features.webresolver.isHttpUrl
import io.ktor.http.encodeURLParameter

/** The page the browser shows when it opens without an address. */
internal const val BROWSER_BLANK_PAGE = "about:blank"

private const val SEARCH_URL = "https://duckduckgo.com/?q="

/**
 * Turns what was typed or pasted into an address: a full http(s) link stays, a bare host ("example.com/x")
 * gets https://, anything else (spaces, no dot) is searched. Null for empty input or a non-web scheme.
 */
internal fun browserInputToUrl(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return null
    if (isHttpUrl(text)) return text
    // javascript:, file:, intent: and the like never load.
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:(//|[a-zA-Z])").containsMatchIn(text) && !looksLikeHostWithPort(text)) return null
    val looksLikeHost = !text.contains(' ') && text.substringBefore('/').substringBefore('?').contains('.')
    return if (looksLikeHost) "https://$text" else SEARCH_URL + text.encodeURLParameter()
}

private fun looksLikeHostWithPort(text: String): Boolean =
    Regex("^[a-zA-Z0-9.-]+:[0-9]+([/?#].*)?$").matches(text)

/** The first http(s) link inside shared text, or null. */
internal fun firstHttpUrlIn(text: String?): String? =
    Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE).find(text.orEmpty())?.value?.trimEnd('.', ',', ')', ';')

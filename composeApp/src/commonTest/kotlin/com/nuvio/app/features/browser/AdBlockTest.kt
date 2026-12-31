package com.nuvio.app.features.browser

import com.nuvio.app.features.webresolver.WebResolverCapture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdBlockTest {

    private val list = AdBlockList.parse(
        """
        # comment line
        tracker.example
        ads.cdn.example
        UPPER.example

        not a host
        localhost
        """.trimIndent(),
    )

    @Test
    fun parseKeepsOnlyPlainHosts() {
        assertEquals(3, list.size)
        assertTrue(list.isListedHost("upper.example"))
        assertFalse(list.isListedHost("localhost"))
    }

    @Test
    fun matchesTheHostAndItsSubdomainsBySuffix() {
        assertTrue(list.isListedHost("tracker.example"))
        assertTrue(list.isListedHost("pixel.tracker.example"))
        assertTrue(list.isListedHost("a.b.tracker.example."))
        assertTrue(list.isListedHost("ADS.CDN.EXAMPLE"))
    }

    @Test
    fun doesNotMatchBySubstringOrSiblingOrParent() {
        assertFalse(list.isListedHost("notracker.example"))
        assertFalse(list.isListedHost("tracker.example.org"))
        assertFalse(list.isListedHost("cdn.example"))
        assertFalse(list.isListedHost("example"))
        assertFalse(list.isListedHost("tracker-example.com"))
        assertFalse(list.isListedHost(null))
        assertFalse(list.isListedHost(""))
    }

    @Test
    fun theTypedPageIsNeverBlocked() {
        assertTrue(list.shouldBlock("https://tracker.example/pixel.gif", typedUrl = "https://films.example/"))
        // The person typed a listed host: that site and its own subdomains load.
        assertFalse(list.shouldBlock("https://tracker.example/", typedUrl = "https://tracker.example/"))
        assertFalse(list.shouldBlock("https://img.tracker.example/a.png", typedUrl = "https://tracker.example/x"))
        // A different listed host is still blocked, redirect hop or sub-resource alike.
        assertTrue(list.shouldBlock("https://ads.cdn.example/hop", typedUrl = "https://tracker.example/"))
        assertFalse(list.shouldBlock("https://films.example/video.mp4", typedUrl = "https://films.example/"))
        assertFalse(list.shouldBlock("not a url", typedUrl = null))
    }

    @Test
    fun ruleJsonIsWellFormedAndWithinTheWebKitLimit() {
        val json = list.contentRuleListJson()
        assertTrue(json.startsWith("[{\"trigger\""))
        assertTrue(json.endsWith("\"action\":{\"type\":\"block\"}}]"))
        // The host is in url-filter (matched against the request), never in if-domain (matched against the top page).
        assertFalse(json.contains("if-domain"))
        assertTrue(json.contains("\"load-type\":[\"third-party\"]"))
        assertTrue(json.contains("\"url-filter\":\"^[^:]+://+([^:/]+\\\\.)?tracker\\\\.example[:/]\""))
        assertEquals(1, list.contentRuleCount())
        assertEquals(1, Regex("\"action\"").findAll(json).count())
        assertEquals("[]", AdBlockList.Empty.contentRuleListJson())

        val many = AdBlockList.parse((1..1200).joinToString("\n") { "h$it.example" })
        assertEquals(1200, many.contentRuleCount())
        assertEquals(1200, Regex("\"action\"").findAll(many.contentRuleListJson()).count())
        assertTrue(many.contentRuleCount() < IOS_MAX_CONTENT_RULES)
    }

    @Test
    fun ruleRegexMatchesTheHostAndItsSubdomainsOnly() {
        // The JSON string holds the regex with JSON escapes; undo them to run what WebKit would run.
        val json = list.contentRuleListJson()
        val pattern = Regex(json.substringAfter("\"url-filter\":\"").substringBefore("\",").replace("\\\\", "\\"))
        assertTrue(pattern.containsMatchIn("https://tracker.example/x.js"))
        assertTrue(pattern.containsMatchIn("https://cdn.tracker.example:8443/x.js"))
        assertTrue(pattern.containsMatchIn("https://tracker.example"))
        assertFalse(pattern.containsMatchIn("https://notracker.example/x.js"))
        assertFalse(pattern.containsMatchIn("https://trackerXexample/x.js"))
        assertFalse(pattern.containsMatchIn("https://other.test/?u=tracker.example/"))
    }

    @Test
    fun hashFollowsTheContentNotTheOrder() {
        val a = AdBlockList.parse("a.example\nb.example")
        val b = AdBlockList.parse("b.example\n# c\na.example")
        assertEquals(a.hash, b.hash)
        assertNotEquals(a.hash, AdBlockList.parse("a.example").hash)
        assertEquals(16, a.hash.length)
    }

    @Test
    fun captureCarriesSizeAndNameWhenGiven() {
        val plain = WebResolverCapture("https://h.example/f", emptyMap())
        assertNull(plain.sizeBytes)
        assertNull(plain.fileName)
        val named = WebResolverCapture("https://h.example/f", emptyMap(), sizeBytes = 42L, fileName = "movie.zip")
        assertEquals(42L, named.sizeBytes)
        assertEquals("movie.zip", named.fileName)
    }
}

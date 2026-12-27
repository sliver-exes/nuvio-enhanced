package com.nuvio.app.features.webresolver

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebResolverPipelineTest {
    private val request = WebResolverRequest("https://host.example/page", mapOf("User-Agent" to "UA", "X-Key" to "k"))

    private fun reply(url: String, type: String, body: String = "", disposition: String? = null, status: Int = 200) =
        WebResolverReply(
            status = status,
            url = url,
            headers = buildMap {
                put("content-type", type)
                disposition?.let { put("content-disposition", it) }
            },
            body = body.encodeToByteArray(),
        )

    private class FakeHttp(private val replies: Map<String, WebResolverReply>) : WebResolverHttp {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): WebResolverReply? {
            calls += url to headers
            return replies[url]
        }
    }

    private fun tier(name: String, timeoutMs: Long = 1_000, log: MutableList<String>, result: WebResolverCapture?) =
        WebResolverTier(name, timeoutMs) { log += "run $name"; result }

    @Test
    fun tiersRunInOrderAndStopAtTheFirstHit() = runTest {
        val order = mutableListOf<String>()
        val hit = WebResolverCapture("https://cdn.example/a.mkv", emptyMap())
        val result = runAutomaticTiers(
            request,
            listOf(tier("one", log = order, result = null), tier("two", log = order, result = hit), tier("three", log = order, result = hit)),
            log = {},
        )
        assertEquals(hit, result)
        assertEquals(listOf("run one", "run two"), order)
    }

    @Test
    fun missesEveryTierReturnsNullSoTheBrowserOpens() = runTest {
        val order = mutableListOf<String>()
        val result = runAutomaticTiers(request, listOf(tier("one", log = order, result = null), tier("two", log = order, result = null)), log = {})
        assertNull(result)
        assertEquals(listOf("run one", "run two"), order)
    }

    @Test
    fun aSlowOrFailingTierIsAMissAndTheNextOneRuns() = runTest {
        val logs = mutableListOf<String>()
        val hit = WebResolverCapture("https://cdn.example/a.mkv", emptyMap())
        val result = runAutomaticTiers(
            request,
            listOf(
                WebResolverTier("slow", 100) { delay(10_000); null },
                WebResolverTier("broken", 100) { error("boom") },
                WebResolverTier("good", 100) { hit },
            ),
            log = { logs += it },
        )
        assertEquals(hit, result)
        assertEquals(listOf("tier=slow timeout", "tier=broken error IllegalStateException", "tier=good hit"), logs)
    }

    @Test
    fun logLinesCarryNoAddresses() = runTest {
        val logs = mutableListOf<String>()
        runAutomaticTiers(request, listOf(tier("http", log = mutableListOf(), result = WebResolverCapture("https://cdn.example/a.mkv", emptyMap()))), log = { logs += it })
        assertTrue(logs.none { it.contains("://") })
    }

    @Test
    fun httpTierTakesAFileAnswerDirectly() = runTest {
        val http = FakeHttp(mapOf(request.url to reply("https://cdn.example/final.mkv", "video/x-matroska")))
        val capture = resolveOverHttp(request, http, log = {})
        assertEquals("https://cdn.example/final.mkv", capture?.url)
        assertEquals(1, http.calls.size)
        assertEquals("k", capture?.headers?.get("X-Key"))
    }

    @Test
    fun httpTierProbesRankedCandidatesAndTakesTheFirstFile() = runTest {
        val html = """
            <a href="/about">about</a>
            <a href="/dl/a.mkv">a</a>
            <a href="/dl/b.mp4">b</a>
        """.trimIndent()
        val http = FakeHttp(
            mapOf(
                request.url to reply(request.url, "text/html", html),
                "https://host.example/dl/a.mkv" to reply("https://host.example/dl/a.mkv", "text/html", "<html>nope"),
                "https://host.example/dl/b.mp4" to reply("https://store.example/b.mp4", "application/octet-stream"),
            ),
        )
        val capture = resolveOverHttp(request, http, log = {})
        assertEquals("https://store.example/b.mp4", capture?.url)
        assertEquals(listOf(request.url, "https://host.example/dl/a.mkv", "https://host.example/dl/b.mp4"), http.calls.map { it.first })
        val probeHeaders = http.calls.last().second
        assertEquals(request.url, probeHeaders["Referer"])
        assertEquals("UA", probeHeaders["User-Agent"])
    }

    @Test
    fun httpTierMissesOnAPageWithoutCandidatesOrOnErrors() = runTest {
        val noLinks = FakeHttp(mapOf(request.url to reply(request.url, "text/html", "<html><a href=\"/about\">x</a>")))
        assertNull(resolveOverHttp(request, noLinks, log = {}))
        val denied = FakeHttp(mapOf(request.url to reply(request.url, "text/html", "<html>", status = 403)))
        assertNull(resolveOverHttp(request, denied, log = {}))
        assertNull(resolveOverHttp(request, FakeHttp(emptyMap()), log = {}))
    }

    @Test
    fun defaultTiersRunHttpBeforeTheHiddenView() {
        assertEquals(listOf("http", "hidden-web"), defaultWebResolverTiers(FakeHttp(emptyMap())).map { it.name })
        assertTrue(defaultWebResolverTiers(FakeHttp(emptyMap())).let { it[0].timeoutMs <= 5_000 && it[1].timeoutMs <= 15_000 })
    }

    @Test
    fun fileFoundInThePageGetsUserAgentRefererAndCookie() = runTest {
        val http = FakeHttp(mapOf("https://cdn.example/v.m3u8" to reply("https://cdn.example/v.m3u8", "application/vnd.apple.mpegurl")))
        val capture = probeCandidates(
            listOf("https://cdn.example/v.m3u8"),
            mapOf("X-Key" to "k"),
            "https://host.example/page",
            "cf_clearance=abc",
            http,
            userAgent = "WebViewUA",
        )
        val headers = capture!!.headers
        assertEquals("WebViewUA", headers["User-Agent"])
        assertEquals("https://host.example/page", headers["Referer"])
        assertEquals("cf_clearance=abc", headers["Cookie"])
        assertEquals("k", headers["X-Key"])
    }
}

package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.webresolver.WebResolverRequest
import com.nuvio.app.features.webresolver.WebResolverTier
import com.nuvio.app.features.webresolver.isBlockingChallenge
import com.nuvio.app.features.webresolver.platformWebResolverHttp
import com.nuvio.app.features.webresolver.probeCandidates
import com.nuvio.app.features.webresolver.probeLandingPage
import com.nuvio.app.features.webresolver.resolveOverHttp
import com.nuvio.app.features.webresolver.runAutomaticTiers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The web resolver's HTTP tier (WebResolverPipeline.kt:88 resolveOverHttp, :109 probeCandidates, :61 runAutomaticTiers,
 * WebResolverDetection.kt:37 probeLandingPage) with the real OkHttp path (platformWebResolverHttp -> httpRequestRaw)
 * against a local server: direct links, redirects, landing pages and bot-check pages. Loopback is 127.0.0.1 for the
 * page and 127.0.0.2 for a second host, so credentials crossing hosts can be seen. The hidden and visible web views
 * (the tiers after "http") need a WebView and are device-only.
 */
class WebResolverSimTest {
    private lateinit var page: SimServer
    private lateinit var cdn: SimServer
    private val video = ByteArray(2048) { (it % 251).toByte() }

    @Before
    fun setUp() {
        page = SimServer("127.0.0.1")
        cdn = SimServer("127.0.0.2")
    }

    @After
    fun tearDown() {
        page.close()
        cdn.close()
    }

    private fun mp4() = SimReply(200, bytes = video, headers = mapOf("Content-Type" to "video/mp4"))

    private fun resolve(url: String, headers: Map<String, String> = emptyMap()) = runBlocking {
        withTimeout(60_000) { resolveOverHttp(WebResolverRequest(url, headers), platformWebResolverHttp, log = {}) }
    }

    @Test
    fun a_direct_link_resolves_to_itself_with_the_source_headers() {
        page.on("GET", "/v/movie.mp4", mp4())
        val url = "${page.base}/v/movie.mp4"
        val capture = assertNotNull(resolve(url, mapOf("Authorization" to "Bearer t", "Cookie" to "a=b", "X-Token" to "9")))
        assertEquals(url, capture.url)
        assertEquals("Bearer t", capture.headers["Authorization"], "same host: credentials stay")
        assertEquals("a=b", capture.headers["Cookie"])
        assertEquals("bytes=0-524287", page.requests.single().header("range"), "the page read is a ranged request")
    }

    @Test
    fun a_redirect_to_the_file_resolves_to_the_final_address() {
        page.on("GET", "/go") { SimReply(302, headers = mapOf("Location" to "/final/movie.mp4")) }
        page.on("GET", "/final/movie.mp4", mp4())
        val capture = assertNotNull(resolve("${page.base}/go"))
        assertEquals("${page.base}/final/movie.mp4", capture.url)
    }

    @Test
    fun a_landing_page_with_a_download_link_resolves_to_the_file() {
        page.on("GET", "/landing", SimReply.html("""<html><body><h1>Your file</h1><a href="/files/episode.mkv">Download</a></body></html>"""))
        page.on("GET", "/files/episode.mkv", mp4())
        val capture = assertNotNull(resolve("${page.base}/landing"))
        assertEquals("${page.base}/files/episode.mkv", capture.url)
        val probe = page.requestsTo("GET", "/files/episode.mkv").single()
        assertEquals("bytes=0-1023", probe.header("range"), "the candidate is probed with the 1 KB request")
        assertEquals("${page.base}/landing", probe.header("referer"), "the page is the Referer")
    }

    @Test
    fun a_bot_check_page_has_no_file_so_the_http_tier_misses_and_the_visible_browser_is_next() {
        page.on("GET", "/protected", SimReply.html("""<html><head><title>Just a moment...</title></head><body>Verify you are human to continue. <iframe src="https://challenges.cloudflare.com/x"></iframe></body></html>"""))
        val request = WebResolverRequest("${page.base}/protected")
        assertNull(resolve(request.url), "no candidate links on a bot-check page")
        val tiers = listOf(WebResolverTier("http", 5_000L) { r -> resolveOverHttp(r, platformWebResolverHttp, log = {}) })
        val logged = mutableListOf<String>()
        val result = runBlocking { runAutomaticTiers(request, tiers, log = { logged += it }) }
        assertNull(result, "no automatic tier found the file: the caller opens the visible browser")
        assertTrue(logged.any { it.contains("tier=http") && it.contains("miss") }, "log: $logged")

        // What the hidden page view reads from the DOM to decide a person has to act (WebResolverCandidates.kt:162).
        assertTrue(isBlockingChallenge("T\tJust a moment\nF\thcaptcha\t300\t80\t1\t0"), "a visible captcha frame blocks")
        assertTrue(isBlockingChallenge("X\t1"), "'verify you are human' text blocks")
        assertFalse(isBlockingChallenge("F\trecaptcha\t256\t60\t1\t1"), "the reCAPTCHA corner badge does not block")
        assertFalse(isBlockingChallenge("F\thcaptcha\t300\t80\t0\t0"), "a hidden frame does not block")
    }

    @Test
    fun the_landing_page_probe_tells_a_page_from_a_file_by_bytes_and_type() {
        // probeLandingPage never asks a loopback address (WebResolverDetection.kt:38), so the mock answers on 127.0.0.2 and 127.0.0.1.
        cdn.on("GET", "/page", SimReply.html("<!DOCTYPE html><html><body>Please click</body></html>"))
        cdn.on("GET", "/octet", SimReply(200, "<html><body>labelled binary</body></html>", mapOf("Content-Type" to "application/octet-stream")))
        cdn.on("GET", "/file.mp4", mp4())
        cdn.on("GET", "/error", SimReply.json("""{"error":"nope"}""", 200))
        val headers = emptyMap<String, String>()
        fun landing(path: String) = runBlocking { probeLandingPage("${cdn.base}$path", headers) }
        // 127.0.0.2 is not one of the names isLoopbackUrl knows (localhost, 127.0.0.1, [::1]), so it is probed.
        assertTrue(landing("/page"), "an HTML page is a landing page")
        assertTrue(landing("/octet"), "a page labelled octet-stream is still a page (body decides)")
        assertFalse(landing("/file.mp4"), "a video is not")
        assertFalse(landing("/error"), "a JSON answer is not")
        page.on("GET", "/page", SimReply.html("<html>x</html>"))
        assertFalse(runBlocking { probeLandingPage("${page.base}/page", headers) }, "127.0.0.1 is never probed")
        assertEquals(0, page.count("GET", "/page"))
    }

    @Test
    fun headers_and_cookies_are_handed_to_the_file_request_but_credentials_stay_on_their_host() {
        page.on("GET", "/start", SimReply.html("""<html><a href="${cdn.base}/cdn/movie.mkv">Download</a><a href="/local/movie.mkv">Local</a></html>"""))
        cdn.on("GET", "/cdn/movie.mkv", mp4())
        val request = WebResolverRequest(
            "${page.base}/start",
            mapOf("Authorization" to "Bearer secret", "Cookie" to "session=src", "X-Api-Key" to "k1", "User-Agent" to "SimAgent"),
        )
        val capture = assertNotNull(runBlocking { withTimeout(60_000) { resolveOverHttp(request, platformWebResolverHttp, log = {}) } })
        assertEquals("${cdn.base}/cdn/movie.mkv", capture.url)
        val seen = cdn.requestsTo("GET", "/cdn/movie.mkv").single()
        assertNull(seen.header("authorization"), "Authorization of the source host must not reach another host")
        assertNull(seen.header("cookie"), "Cookie of the source host must not reach another host")
        assertEquals("k1", seen.header("x-api-key"), "other headers go along")
        assertEquals("SimAgent", seen.header("user-agent"))
        assertEquals("${page.base}/start", seen.header("referer"))
        assertNull(capture.headers["Authorization"])
        assertEquals("k1", capture.headers["X-Api-Key"], "the capture carries the headers playback must send")
    }

    @Test
    fun a_web_view_cookie_is_sent_with_the_probe_and_kept_in_the_capture() {
        cdn.on("GET", "/cdn/a.mkv", mp4())
        val capture = assertNotNull(
            runBlocking {
                withTimeout(60_000) {
                    probeCandidates(
                        candidates = listOf("${cdn.base}/cdn/a.mkv"),
                        pageHeaders = mapOf("Authorization" to "Bearer secret"),
                        pageUrl = "${page.base}/page",
                        cookie = "cf_clearance=abc",
                        http = platformWebResolverHttp,
                        sourceUrl = "${page.base}/page",
                        userAgent = "WebViewAgent",
                    )
                }
            },
        )
        val seen = cdn.requests.single()
        assertEquals("cf_clearance=abc", seen.header("cookie"))
        assertEquals("WebViewAgent", seen.header("user-agent"))
        assertNull(seen.header("authorization"))
        assertEquals("cf_clearance=abc", capture.headers["Cookie"])
    }
}

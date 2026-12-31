package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.MirrorActions
import com.nuvio.app.features.browser.MirrorKind
import com.nuvio.app.features.browser.ProbedMirror
import com.nuvio.app.features.browser.canPlay
import com.nuvio.app.features.browser.mirrorCandidatesFromScan
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.probeAllCandidates
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.webresolver.WebResolverCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The in-app browser's mirror probe (browser/MirrorProbe.kt probeAllCandidates / probeMirror) and the Play and Download
 * hand-offs (BrowserMirrorController, ArchiveStreamGate.proxied with a name hint), run with the app's real HTTP client
 * (platformMirrorProbeHttp -> httpRequestRaw) against local servers. 127.0.0.1 is the page, 127.0.0.2 a second host.
 * The WebView that finds the links is device-only; its DOM scan text is fed in as a string. The download of a link and
 * its extraction run in BrowserMirrorSimDownloadTest (it needs Robolectric).
 */
class BrowserMirrorSimTest {
    private lateinit var page: SimServer
    private lateinit var cdn: SimServer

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

    private val mp4 = ByteArray(4096) { (it % 251).toByte() }

    private fun probe(
        candidates: List<String>,
        pageUrl: String = "${page.base}/post",
        cookie: String? = null,
        pageHeaders: Map<String, String> = emptyMap(),
    ): List<ProbedMirror> = runBlocking {
        withTimeout(60_000) {
            probeAllCandidates(
                candidates = candidates,
                pageHeaders = pageHeaders,
                pageUrl = pageUrl,
                cookieFor = { cookie },
                userAgent = "SimBrowser/1.0",
                http = platformMirrorProbeHttp,
            )
        }
    }

    // 1
    @Test
    fun b1_three_mirrors_one_works_all_are_probed_in_order() {
        page.on("GET", "/m/a.mp4", SimReply(404, "gone"))
        page.on("HEAD", "/m/a.mp4", SimReply(404, "gone"))
        page.on("GET", "/m/b.mp4", SimReply.html("<html><body>captcha</body></html>"))
        page.on("HEAD", "/m/b.mp4", SimReply(200, headers = mapOf("Content-Type" to "text/html")))
        page.on("GET", "/m/c.mp4", simFile(mp4))
        page.on("HEAD", "/m/c.mp4", simFile(mp4))
        val urls = listOf("/m/a.mp4", "/m/b.mp4", "/m/c.mp4").map { page.base + it }
        val result = probe(urls)
        assertEquals(3, result.size, "every candidate is reported")
        assertEquals(listOf(false, false, true), result.map { it.alive }, result.joinToString { "${it.fileName}:${it.alive}:${it.deadReason}" })
        assertEquals("HTTP 404", result[0].deadReason)
        assertEquals("web page", result[1].deadReason)
        val good = result[2]
        assertEquals(4096L, good.sizeBytes)
        assertEquals("video/mp4", good.mimeType)
        assertEquals("c.mp4", good.fileName)
        assertEquals("127.0.0.1", good.host)
        assertEquals(MirrorKind.Video, good.kind)
        assertTrue(good.supportsRange)
        // Sequential: all of a.mp4's requests come before b.mp4's, and b's before c's.
        val order = page.requests.map { it.path }.filter { it.startsWith("/m/") }
        assertEquals(order.sorted(), order, "probed one after the other in candidate order: $order")
        assertEquals(listOf("HEAD", "GET"), page.requests.filter { it.path == "/m/c.mp4" }.map { it.method }, "HEAD first, then the range GET")
        assertEquals("bytes=0-0", page.requestsTo("GET", "/m/c.mp4").single().header("range"))
    }

    // 2
    @Test
    fun b2_a_host_that_refuses_range_is_kept_without_range_and_an_archive_there_is_download_only() {
        page.on("GET", "/v/movie.mkv", simFile(mp4, "video/x-matroska", ranges = false))
        page.on("HEAD", "/v/movie.mkv", simFile(mp4, "video/x-matroska", ranges = false))
        val zip = storedZip("clip.mkv", mp4)
        page.on("GET", "/z/pack.zip", simFile(zip, "application/zip", ranges = false))
        page.on("HEAD", "/z/pack.zip", simFile(zip, "application/zip", ranges = false))
        val (video, archive) = probe(listOf("${page.base}/v/movie.mkv", "${page.base}/z/pack.zip"))
        assertTrue(video.alive && !video.supportsRange, "a video without Range still plays (the player copes)")
        assertEquals(4096L, video.sizeBytes, "size from Content-Length of the full answer")
        assertTrue(video.canPlay())
        assertTrue(archive.alive && archive.kind == MirrorKind.Archive)
        assertFalse(archive.supportsRange)
        assertFalse(archive.canPlay(), "an archive that refuses Range has Download only")
        assertEquals(zip.size.toLong(), archive.sizeBytes)
        val opened = ArrayList<PlayerLaunch>()
        val controller = BrowserMirrorController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            actions = MirrorActions(play = { opened += it; true }, profileId = { 1 }, archiveProxy = { _, _, _ -> error("must not be asked") }),
        )
        controller.play(archive)
        assertTrue(opened.isEmpty(), "Play on a no-Range archive does nothing")
        controller.play(video)
        val launch = opened.single()
        assertEquals(video.url, launch.sourceUrl)
        assertEquals("SimBrowser/1.0", launch.sourceHeaders["User-Agent"], "the player gets the headers")
    }

    // 3
    @Test
    fun b3_an_html_page_labelled_octet_stream_is_dropped() {
        val html = "<!DOCTYPE html><html><body>Please wait 5 seconds</body></html>".toByteArray()
        page.on("GET", "/x/get.php", simFile(html, "application/octet-stream", ranges = false))
        page.on("HEAD", "/x/get.php", simFile(html, "application/octet-stream", ranges = false))
        val fragment = "<p>oops</p>".toByteArray()
        page.on("GET", "/x/dl", simFile(fragment, "application/octet-stream", ranges = true))
        page.on("HEAD", "/x/dl", simFile(fragment, "application/octet-stream"))
        val (full, partial) = probe(listOf("${page.base}/x/get.php", "${page.base}/x/dl"))
        assertFalse(full.alive, "page body behind octet-stream: ${full.deadReason}")
        assertEquals("web page", full.deadReason)
        assertFalse(partial.alive, "one byte '<' from the range answer: ${partial.deadReason}")
        assertEquals("web page", partial.deadReason)
    }

    // 4
    @Test
    fun b4_a_link_that_needs_the_page_cookie_and_referer_is_probed_with_them() {
        val pageUrl = "${page.base}/post"
        cdn.on("GET", "/f/ep1.mkv", simFile(mp4, "video/x-matroska", cookie = "sid=abc", referer = pageUrl))
        cdn.on("HEAD", "/f/ep1.mkv", simFile(mp4, "video/x-matroska", cookie = "sid=abc", referer = pageUrl))
        val url = "${cdn.base}/f/ep1.mkv"
        val without = probe(listOf(url), pageUrl = pageUrl, cookie = null).single()
        assertFalse(without.alive, "without the cookie the host answers 403")
        assertEquals("HTTP 403", without.deadReason)
        cdn.requests.clear()
        val with = probe(listOf(url), pageUrl = pageUrl, cookie = "sid=abc", pageHeaders = mapOf("Authorization" to "Bearer page-secret")).single()
        assertTrue(with.alive, with.deadReason)
        assertEquals("sid=abc", with.headers["Cookie"], "the mirror carries the cookie for Play and Download")
        assertEquals(pageUrl, with.headers["Referer"])
        assertEquals("SimBrowser/1.0", with.headers["User-Agent"])
        cdn.requests.forEach { request ->
            assertEquals("sid=abc", request.header("cookie"), "${request.method}")
            assertEquals(pageUrl, request.header("referer"))
            assertEquals("SimBrowser/1.0", request.header("user-agent"))
            assertNull(request.header("authorization"), "the page's Authorization never reaches another host")
        }
    }

    // 5
    @Test
    fun b5_a_host_that_answers_405_to_head_falls_back_to_the_range_get() {
        page.on("HEAD", "/h/show.mp4", simFile(mp4, head405 = true))
        page.on("GET", "/h/show.mp4", simFile(mp4, head405 = true))
        val mirror = probe(listOf("${page.base}/h/show.mp4")).single()
        assertTrue(mirror.alive, mirror.deadReason)
        assertEquals(4096L, mirror.sizeBytes, "size from Content-Range's total")
        assertTrue(mirror.supportsRange)
        assertEquals(listOf("HEAD", "GET"), page.requests.map { it.method })
        assertEquals("bytes=0-0", page.requests.last().header("range"))
    }

    // 6
    @Test
    fun b6_a_zip_known_only_by_its_content_disposition_name_is_an_archive_and_passes_the_name_hint() {
        val zip = storedZip("film.mkv", mp4)
        val handler = simFile(zip, "application/octet-stream", disposition = "attachment; filename=\"Season.Pack.zip\"")
        page.on("GET", "/download.php", handler)
        page.on("HEAD", "/download.php", handler)
        val url = "${page.base}/download.php?id=7"
        val mirror = probe(listOf(url)).single()
        assertTrue(mirror.alive, mirror.deadReason)
        assertEquals("Season.Pack.zip", mirror.fileName)
        assertEquals(MirrorKind.Archive, mirror.kind)
        assertTrue(mirror.canPlay(), "Range works, so Play is offered")
        assertFalse(ArchiveStreamGate.worthProbing(url), "the URL alone does not look like an archive")
        assertTrue(ArchiveStreamGate.worthProbing(url, mirror.fileName), "the name hint does")
    }

    // pure scan: no network, ad hosts dropped
    @Test
    fun b0_the_dom_scan_text_gives_candidates_without_any_request() {
        val scan = listOf(
            "V\t-1\t${page.base}/play/clip.mp4",
            "A\t${page.base}/files/pack.zip",
            "A\thttps://ads.doubleclick.net/x/banner.mp4",
            "A\t${page.base}/about",
            "T\tA page",
        ).joinToString("\n")
        val found = mirrorCandidatesFromScan(scan, "${page.base}/post")
        assertEquals(listOf("${page.base}/play/clip.mp4", "${page.base}/files/pack.zip"), found)
        assertEquals(0, page.requests.size)
    }

    @Test
    fun b0_a_capture_opens_the_sheet_and_lists_the_captured_file_with_its_own_headers() {
        val handler = simFile(mp4, "video/mp4", cookie = "t=1")
        page.on("GET", "/cap/a.mp4", handler)
        page.on("HEAD", "/cap/a.mp4", handler)
        val downloads = ArrayList<Triple<String, Map<String, String>, String?>>()
        val controller = BrowserMirrorController(
            scope = CoroutineScope(Dispatchers.Default),
            http = platformMirrorProbeHttp,
            actions = MirrorActions(
                download = { url, headers, name -> downloads += Triple(url, headers, name); DownloadEnqueueResult.Started },
                profileId = { 1 },
            ),
        )
        controller.onCapture(
            WebResolverCapture("${page.base}/cap/a.mp4", mapOf("Cookie" to "t=1", "Referer" to "${page.base}/p"), sizeBytes = 4096L, fileName = "a.mp4"),
        )
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && (controller.state.value.probing || controller.state.value.mirrors.isEmpty())) Thread.sleep(25)
        val state = controller.state.value
        assertTrue(state.sheetOpen)
        val mirror = state.mirrors.single()
        assertTrue(mirror.alive, mirror.deadReason)
        controller.download(mirror)
        assertEquals(Triple(mirror.url, mirror.headers, "a.mp4"), downloads.single())
        assertEquals("t=1", downloads.single().second["Cookie"])
    }
}

/** A zip with one stored (uncompressed) entry, the layout that streams in place. */
internal fun storedZip(entryName: String, content: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = content.size.toLong()
            compressedSize = content.size.toLong()
            crc = CRC32().also { it.update(content) }.value
        }
        zip.putNextEntry(entry)
        zip.write(content)
        zip.closeEntry()
    }
    return out.toByteArray()
}

/** A file server: HEAD, Range (206 + Content-Range) when [ranges], an optional required cookie and Referer, an optional 405 on HEAD. */
internal fun simFile(
    bytes: ByteArray,
    type: String = "video/mp4",
    ranges: Boolean = true,
    head405: Boolean = false,
    cookie: String? = null,
    referer: String? = null,
    disposition: String? = null,
): (SimRequest) -> SimReply = { request ->
    val common = buildMap {
        put("Content-Type", type)
        disposition?.let { put("Content-Disposition", it) }
    }
    when {
        cookie != null && request.header("cookie")?.contains(cookie) != true -> SimReply(403, "denied")
        referer != null && request.header("referer") != referer -> SimReply(403, "hotlink")
        request.method == "HEAD" && head405 -> SimReply(405, "no head")
        request.method == "HEAD" -> SimReply(200, headers = common + ("Content-Length" to bytes.size.toString()) + ("Accept-Ranges" to "bytes"))
        else -> {
            val range = Regex("""bytes=(\d+)-(\d*)""").matchEntire(request.header("range").orEmpty().trim())
            if (range == null || !ranges) {
                SimReply(200, bytes = bytes, headers = common)
            } else {
                val from = range.groupValues[1].toInt()
                val to = range.groupValues[2].toIntOrNull()?.coerceAtMost(bytes.size - 1) ?: (bytes.size - 1)
                SimReply(206, bytes = bytes.copyOfRange(from, to + 1), headers = common + ("Content-Range" to "bytes $from-$to/${bytes.size}"))
            }
        }
    }
}

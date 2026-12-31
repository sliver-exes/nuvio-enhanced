package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.BrowserMirrorState
import com.nuvio.app.features.browser.MirrorActions
import com.nuvio.app.features.browser.MirrorKind
import com.nuvio.app.features.browser.MirrorNotice
import com.nuvio.app.features.browser.MirrorStatus
import com.nuvio.app.features.browser.ProbedMirror
import com.nuvio.app.features.browser.canPlay
import com.nuvio.app.features.browser.mirrorCandidatesFromScan
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.probeAllCandidates
import com.nuvio.app.features.browser.rankedFiles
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The in-app browser's strict mirror check (browser/MirrorProbe.kt probeMirror / probeAllCandidates) and the Play and
 * Download hand-offs (BrowserMirrorController), run with the app's real HTTP client (platformMirrorProbeHttp ->
 * httpRequestRaw) against local servers. 127.0.0.1 is the page, 127.0.0.2 a second host. A link is a FILE only when a
 * real GET of the first 64 KB answers 200/206 and the bytes carry a media or archive signature; a 200 HTML answer is a
 * PAGE (searched for files, else "Open page"); everything else is DEAD and never listed. The WebView that finds the
 * links (and the hidden web view tier) is device-only; the DOM scan text is fed in as a string.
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

    private val mp4 = fakeMp4(4096)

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

    private fun serve(server: SimServer, path: String, handler: (SimRequest) -> SimReply) {
        server.on("GET", path, handler)
        server.on("HEAD", path, handler)
    }

    private fun controller(actions: MirrorActions, scope: CoroutineScope = CoroutineScope(Dispatchers.Default)) =
        BrowserMirrorController(scope = scope, http = platformMirrorProbeHttp, actions = actions, hiddenTier = null)

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun BrowserMirrorController.probed(): BrowserMirrorState {
        waitFor("probing to end") { state.value.sheetOpen && !state.value.probing }
        return state.value
    }

    // 1: 3 mirrors, 1 works
    @Test
    fun b1_three_mirrors_one_works_and_only_it_is_offered() {
        serve(page, "/m/a.mp4") { SimReply(404, "gone") }
        serve(page, "/m/b.mp4") { SimReply(403, "denied") }
        serve(page, "/m/c.mp4", simFile(mp4))
        val urls = listOf("/m/a.mp4", "/m/b.mp4", "/m/c.mp4").map { page.base + it }
        val result = probe(urls)
        assertEquals(1, result.size, "dead mirrors are not listed: ${result.map { it.url }}")
        val good = result.single()
        assertEquals(MirrorStatus.File, good.status)
        assertEquals(4096L, good.sizeBytes)
        assertEquals("video/mp4", good.mimeType)
        assertEquals("c.mp4", good.fileName)
        assertEquals("127.0.0.1", good.host)
        assertEquals(MirrorKind.Video, good.kind)
        assertTrue(good.supportsRange)
        val order = page.requests.map { it.path }.filter { it.startsWith("/m/") }
        assertEquals(order.sorted(), order, "probed one after the other in candidate order: $order")
        assertEquals("bytes=0-65535", page.requestsTo("GET", "/m/c.mp4").single().header("range"), "the strict check reads the first 64 KB")
    }

    // 2: Range refused
    @Test
    fun b2_a_host_that_refuses_range_is_kept_without_range_and_an_archive_there_is_download_only() {
        serve(page, "/v/movie.mkv", simFile(fakeMkv(4096), "video/x-matroska", ranges = false))
        val zip = storedZip("clip.mkv", fakeMkv(2000))
        serve(page, "/z/pack.zip", simFile(zip, "application/zip", ranges = false))
        val (video, archive) = probe(listOf("${page.base}/v/movie.mkv", "${page.base}/z/pack.zip"))
        assertTrue(video.alive && !video.supportsRange, "a video without Range still plays")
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
            hiddenTier = null,
        )
        controller.play(archive)
        assertTrue(opened.isEmpty(), "Play on a no-Range archive does nothing")
    }

    // 3: HTML labelled octet-stream is a page, never a file
    @Test
    fun b3_an_html_page_labelled_octet_stream_is_never_a_file() {
        val html = "<!DOCTYPE html><html><body>Please wait 5 seconds</body></html>".toByteArray()
        serve(page, "/x/get.php", simFile(html, "application/octet-stream", ranges = false))
        val result = probe(listOf("${page.base}/x/get.php"))
        assertEquals(emptyList(), result.rankedFiles(), "no file")
        assertEquals(MirrorStatus.Page, result.single().status, "it is a page that needs the person: Open page")
    }

    // 4: cookie + referer
    @Test
    fun b4_a_link_that_needs_the_page_cookie_and_referer_is_probed_with_them() {
        val pageUrl = "${page.base}/post"
        serve(cdn, "/f/ep1.mkv", simFile(fakeMkv(4096), "video/x-matroska", cookie = "sid=abc", referer = pageUrl))
        val url = "${cdn.base}/f/ep1.mkv"
        assertEquals(emptyList(), probe(listOf(url), pageUrl = pageUrl, cookie = null), "without the cookie the host answers 403: hidden")
        cdn.requests.clear()
        val with = probe(listOf(url), pageUrl = pageUrl, cookie = "sid=abc", pageHeaders = mapOf("Authorization" to "Bearer page-secret")).single()
        assertTrue(with.alive, with.deadReason)
        assertEquals("sid=abc", with.headers["Cookie"], "the mirror carries the cookie for Play and Download")
        assertEquals(pageUrl, with.headers["Referer"])
        assertEquals("SimBrowser/1.0", with.headers["User-Agent"])
        cdn.requests.forEach { request ->
            assertEquals("sid=abc", request.header("cookie"), request.method)
            assertEquals(pageUrl, request.header("referer"))
            assertEquals("SimBrowser/1.0", request.header("user-agent"))
            assertNull(request.header("authorization"), "the page's Authorization never reaches another host")
        }
    }

    // M5 of REGRESSION-430: a redirect to another host never carries the first host's cookie
    @Test
    fun b4b_a_cross_host_redirect_gets_no_cookie_and_a_same_host_redirect_keeps_it() {
        val pageUrl = "${page.base}/post"
        serve(cdn, "/final.mkv", simFile(fakeMkv(4096), "video/x-matroska"))
        // An open redirect on the page's host: the person is signed in there, the target is another host.
        serve(page, "/out") { SimReply(302, "", mapOf("Location" to "${cdn.base}/final.mkv")) }
        val result = probe(listOf("${page.base}/out"), pageUrl = pageUrl, cookie = "sid=abc", pageHeaders = mapOf("Authorization" to "Bearer page-secret"))
        assertTrue(result.single().alive, "the redirect is still followed to the file")
        assertTrue(page.requests.any { it.path == "/out" && it.header("cookie") == "sid=abc" }, "the first host gets its own cookie")
        assertTrue(cdn.requests.isNotEmpty())
        cdn.requests.forEach { request ->
            assertNull(request.header("cookie"), "no cookie reaches the other host: ${request.method}")
            assertNull(request.header("authorization"), "no Authorization either")
        }
        // Play and Download get the probed pair: the final URL with headers that carry no credentials.
        val probed = result.single()
        assertEquals("${cdn.base}/final.mkv", probed.url)
        assertTrue(probed.headers.keys.none { it.equals("Cookie", true) || it.equals("Authorization", true) }, "probed headers: ${probed.headers.keys}")
        val launches = ArrayList<PlayerLaunch>()
        val downloads = ArrayList<Map<String, String>>()
        val actionsController = controller(MirrorActions(
            play = { launches += it; true },
            download = { _, headers, _ -> downloads += headers; DownloadEnqueueResult.Started },
            profileId = { 1 },
        ))
        actionsController.play(probed)
        waitFor("play") { launches.isNotEmpty() }
        assertEquals("${cdn.base}/final.mkv", launches.single().sourceUrl)
        assertTrue(launches.single().sourceHeaders.keys.none { it.equals("Cookie", true) || it.equals("Authorization", true) }, "Play headers: ${launches.single().sourceHeaders.keys}")
        actionsController.download(probed)
        waitFor("download") { downloads.isNotEmpty() }
        assertTrue(downloads.single().keys.none { it.equals("Cookie", true) || it.equals("Authorization", true) }, "Download headers: ${downloads.single().keys}")

        // Same host: the cookie stays through the hop.
        serve(page, "/in", simFile(fakeMkv(4096), "video/x-matroska", cookie = "sid=abc"))
        serve(page, "/hop") { SimReply(302, "", mapOf("Location" to "/in")) }
        val same = probe(listOf("${page.base}/hop"), pageUrl = pageUrl, cookie = "sid=abc").single()
        assertTrue(same.alive, same.deadReason)
        assertTrue(page.requests.filter { it.path == "/in" }.all { it.header("cookie") == "sid=abc" })
    }

    // 5: HEAD is only a hint
    @Test
    fun b5_head_200_but_get_403_is_dead_and_head_is_never_asked() {
        page.on("HEAD", "/h/show.mp4", simFile(mp4))
        page.on("GET", "/h/show.mp4", SimReply(403, "denied"))
        assertEquals(emptyList(), probe(listOf("${page.base}/h/show.mp4")))
        assertTrue(page.requests.all { it.method == "GET" }, "the check is a real GET: ${page.requests}")
    }

    // 6: zip named only by Content-Disposition
    @Test
    fun b6_a_zip_known_only_by_its_content_disposition_name_is_an_archive_and_passes_the_name_hint() {
        val zip = storedZip("film.mkv", fakeMkv(4096))
        serve(page, "/download.php", simFile(zip, "application/octet-stream", disposition = "attachment; filename=\"Season.Pack.zip\""))
        val url = "${page.base}/download.php?id=7"
        val mirror = probe(listOf(url)).single()
        assertTrue(mirror.alive, mirror.deadReason)
        assertEquals("Season.Pack.zip", mirror.fileName)
        assertEquals(MirrorKind.Archive, mirror.kind, "from the PK signature")
        assertTrue(mirror.canPlay(), "Range works, so Play is offered")
        assertFalse(ArchiveStreamGate.worthProbing(url), "the URL alone does not look like an archive")
        assertTrue(ArchiveStreamGate.worthProbing(url, mirror.fileName), "the name hint does")
    }

    // 9: error statuses
    @Test
    fun b9_401_403_404_410_429_and_5xx_mirrors_are_never_offered() {
        val codes = listOf(401, 403, 404, 410, 429, 500, 503)
        codes.forEach { code -> serve(page, "/e/$code.mp4") { SimReply(code, "no") } }
        serve(page, "/e/ok.mp4", simFile(mp4))
        val result = probe(codes.map { "${page.base}/e/$it.mp4" } + "${page.base}/e/ok.mp4")
        assertEquals(listOf("${page.base}/e/ok.mp4"), result.map { it.url })
    }

    // 10: 200 HTML body, JSON, bytes with no signature
    @Test
    fun b10_html_body_json_and_unknown_bytes_are_not_files() {
        serve(page, "/d/page.mp4", simFile("<html><body>hi</body></html>".toByteArray(), "video/mp4"))
        serve(page, "/d/api.mp4", simFile("""{"error":"expired"}""".toByteArray(), "video/mp4"))
        serve(page, "/d/junk.mp4", simFile(ByteArray(2048) { (it % 7 + 1).toByte() }, "video/mp4"))
        val result = probe(listOf("${page.base}/d/page.mp4", "${page.base}/d/api.mp4", "${page.base}/d/junk.mp4"))
        assertEquals(emptyList(), result.rankedFiles(), "a video content type is not enough, the bytes decide")
        assertEquals(listOf("${page.base}/d/page.mp4"), result.map { it.url }, "only the HTML body is kept, as a page to open")
    }

    // 11: pages
    @Test
    fun b11_a_page_that_links_to_a_working_file_offers_the_file() {
        serve(page, "/p/one.html") { SimReply.html("""<html><body><a href="/files/episode.mkv">Download</a></body></html>""") }
        serve(page, "/files/episode.mkv", simFile(fakeMkv(4096), "video/x-matroska"))
        val result = probe(listOf("${page.base}/p/one.html"))
        val file = result.single()
        assertEquals(MirrorStatus.File, file.status)
        assertEquals("${page.base}/files/episode.mkv", file.url)
        assertEquals("${page.base}/p/one.html", file.viaPage)
        assertEquals("${page.base}/p/one.html", file.headers["Referer"], "the page is the Referer of the file")
    }

    @Test
    fun b12_a_page_that_needs_a_click_is_offered_as_open_page() {
        serve(page, "/p/click.html") { SimReply.html("""<html><body><button id="go">Get link</button><div class="g-recaptcha"></div></body></html>""") }
        val row = probe(listOf("${page.base}/p/click.html")).single()
        assertEquals(MirrorStatus.Page, row.status)
        assertEquals("${page.base}/p/click.html", row.url)
        val opened = ArrayList<String>()
        val controller = controller(MirrorActions(openPage = { opened += it }, profileId = { 1 }))
        controller.openPage(row)
        assertEquals(listOf(row.url), opened)
    }

    @Test
    fun b13_a_page_whose_only_file_is_403_is_hidden() {
        serve(page, "/p/dead.html") { SimReply.html("""<html><body><a href="/files/locked.mkv">Download</a></body></html>""") }
        serve(page, "/files/locked.mkv") { SimReply(403, "denied") }
        assertEquals(emptyList(), probe(listOf("${page.base}/p/dead.html")))
    }

    // 14: link dies between probe and tap
    @Test
    fun b14_a_link_that_dies_between_the_probe_and_the_tap_falls_back_to_the_next_working_one() {
        var firstAlive = true
        serve(page, "/m/big.mkv") { request -> if (firstAlive) simFile(fakeMkv(8192), "video/x-matroska")(request) else SimReply(404, "gone") }
        serve(page, "/m/small.mkv", simFile(fakeMkv(4096), "video/x-matroska"))
        val downloads = ArrayList<String>()
        val controller = controller(MirrorActions(download = { url, _, _ -> downloads += url; DownloadEnqueueResult.Started }, profileId = { 1 }))
        controller.onCapture(WebResolverCapture("${page.base}/m/big.mkv", mapOf("Referer" to "${page.base}/p"), sizeBytes = 8192L, fileName = "big.mkv"))
        controller.onCapture(WebResolverCapture("${page.base}/m/small.mkv", mapOf("Referer" to "${page.base}/p"), sizeBytes = 4096L, fileName = "small.mkv"))
        waitFor("both probed") { controller.state.value.files.size == 2 && !controller.state.value.probing }
        val ranked = controller.state.value.files
        assertEquals("big.mkv", ranked.first().fileName, "the larger verified video is first")
        firstAlive = false
        controller.download(ranked.first())
        waitFor("the fallback download") { downloads.isNotEmpty() }
        assertEquals(listOf("${page.base}/m/small.mkv"), downloads, "the dead link is skipped")
        assertEquals(MirrorNotice.FellBack, controller.state.value.notice)
        assertEquals(1, controller.state.value.files.size, "the dead link left the list")

        serve(page, "/m/small.mkv") { SimReply(410, "gone") }
        controller.download(controller.state.value.files.single())
        waitFor("all died") { controller.state.value.notice == MirrorNotice.AllDied }
        assertEquals(1, downloads.size, "nothing is queued when no link is left")
        assertTrue(controller.state.value.noneFound, "the sheet says: No working link found")
    }

    // 15: one retry
    @Test
    fun b15_a_dropped_connection_is_retried_once() {
        var calls = 0
        serve(page, "/r/a.mp4") { request -> if (calls++ == 0) SimReply.drop() else simFile(mp4)(request) }
        assertTrue(probe(listOf("${page.base}/r/a.mp4")).single().alive)
        assertEquals(2, page.count("GET", "/r/a.mp4"))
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
        serve(page, "/cap/a.mp4", simFile(mp4, "video/mp4", cookie = "t=1"))
        val downloads = ArrayList<Triple<String, Map<String, String>, String?>>()
        val controller = controller(
            MirrorActions(download = { url, headers, name -> downloads += Triple(url, headers, name); DownloadEnqueueResult.Started }, profileId = { 1 }),
        )
        controller.onCapture(
            WebResolverCapture("${page.base}/cap/a.mp4", mapOf("Cookie" to "t=1", "Referer" to "${page.base}/p"), sizeBytes = 4096L, fileName = "a.mp4"),
        )
        val state = controller.probed()
        val mirror = state.files.single()
        controller.download(mirror)
        waitFor("download") { downloads.isNotEmpty() }
        assertEquals(mirror.url, downloads.single().first)
        assertEquals("t=1", downloads.single().second["Cookie"])
        assertEquals("a.mp4", downloads.single().third)
    }
}

/** MP4 start: size, "ftyp" at 4. */
internal fun fakeMp4(size: Int) = ByteArray(size) { (it % 251).toByte() }.also { "ftyp".forEachIndexed { i, c -> it[4 + i] = c.code.toByte() } }

/** MKV start: the EBML magic. */
internal fun fakeMkv(size: Int) = ByteArray(size) { (it * 31 % 253).toByte() }.also { it[0] = 0x1A; it[1] = 0x45; it[2] = 0xDF.toByte(); it[3] = 0xA3.toByte() }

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

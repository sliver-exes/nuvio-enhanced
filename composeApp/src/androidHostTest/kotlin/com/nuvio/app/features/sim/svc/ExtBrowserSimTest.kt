package com.nuvio.app.features.sim.svc

import android.content.Context
import com.nuvio.app.features.archive.ArchiveServers
import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.AutoPage
import com.nuvio.app.features.browser.AutoResult
import com.nuvio.app.features.browser.ClickControl
import com.nuvio.app.features.browser.FindFailure
import com.nuvio.app.features.browser.HostRecipes
import com.nuvio.app.features.browser.autoFindDirectLink
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.BrowserMirrorState
import com.nuvio.app.features.browser.HostFileMemory
import com.nuvio.app.features.browser.HostMemoryStore
import com.nuvio.app.features.browser.MirrorAction
import com.nuvio.app.features.browser.MirrorActions
import com.nuvio.app.features.browser.MirrorKind
import com.nuvio.app.features.browser.WebLinkTarget
import com.nuvio.app.features.browser.openStreamWebLink
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.probeAllCandidates
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.player.PlaybackNetworkState
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.webresolver.WebNavigationResponse
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.captureHeaders
import com.nuvio.app.features.webresolver.contentDispositionFileName
import com.nuvio.app.features.webresolver.shouldCaptureResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Bug (Nuvio 4.3.0): a file-host stream link (a HubCloud page) opened in Chrome and its Download went to Chrome.
 * Cause: MainAppContent.openExternalStreamUrl called uriHandler.openUri for every external stream URL. Fixed by
 * openStreamWebLink (features/browser/BrowserLinkPrefs.kt). Every scenario here runs real Nuvio code against real HTTP:
 *  x1: HubCloud-like flow. Landing page -> script Download button -> 302 chain -> CDN zip (Content-Disposition, Range,
 *      cookie + Referer required). A browser that follows the page is emulated over HTTP (the WebView itself is
 *      device-only); the final response goes through the real shouldCaptureResponse / captureHeaders, then the real
 *      controller: strict check, sheet, Play (zip through ArchiveStreamGate.proxied) and Download.
 *  x1b: the same file reached with a target=_blank link and a longer 302 chain.
 *  x2: an external stream link goes to the in-app browser and never to openUri; the External setting, and every
 *      non-web scheme, still go to the system. MainAppContent routes through it (source check).
 *  x3: the site's file kind and the person's last action are remembered per host and survive a new controller; that
 *      action is the primary button.
 *  x4: a virtual stored Zip64 zip over 5 GB (generated on the fly, with Range) streams through proxied(), and the
 *      entry is read and seeked at archive offsets beyond 4 GiB.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtBrowserSimTest {
    private lateinit var page: SimServer
    private lateinit var cdn: SimServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        page = SimServer("127.0.0.1")
        cdn = SimServer("127.0.0.2")
        PlaybackNetworkState.acquire(context)
        runCatching {
            val field = PlaybackNetworkState::class.java.getDeclaredField("_online")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(PlaybackNetworkState) as MutableStateFlow<Boolean>).value = true
        }
    }

    @After
    fun tearDown() {
        page.close()
        cdn.close()
        PlaybackNetworkState.release()
    }

    private class MapStore : HostMemoryStore {
        val values = HashMap<String, String>()
        override fun load(key: String): String? = values[key]
        override fun save(key: String, value: String) {
            values[key] = value
        }
    }

    private class Recorded {
        val played = ArrayList<PlayerLaunch>()
        val downloads = ArrayList<Triple<String, Map<String, String>, String?>>()
        fun actions(proxy: (suspend (String, Map<String, String>, String?) -> String?)? = null) = MirrorActions(
            play = { launch -> played += launch; true },
            download = { url, headers, name -> downloads += Triple(url, headers, name); DownloadEnqueueResult.Started },
            profileId = { 1 },
            archiveProxy = proxy ?: { url, headers, hint -> ArchiveStreamGate.proxied(url, headers, hint) },
        )
    }

    private fun controller(recorded: Recorded, memory: HostFileMemory) = BrowserMirrorController(
        scope = CoroutineScope(Dispatchers.Default),
        http = platformMirrorProbeHttp,
        actions = recorded.actions(),
        memory = memory,
        hiddenTier = null,
    )

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun BrowserMirrorController.probed(): BrowserMirrorState {
        waitFor("probing to end") { state.value.sheetOpen && !state.value.probing }
        return state.value
    }

    private fun serve(server: SimServer, path: String, handler: (SimRequest) -> SimReply) {
        server.on("GET", path, handler)
        server.on("HEAD", path, handler)
    }

    /**
     * What the WebView does after a tap, over real HTTP: follows redirects hop by hop (cookies kept, Referer = the page)
     * and stops at the first response the app captures. Returns the capture the platform view would hand to the controller.
     */
    private fun navigateToCapture(pageUrl: String, firstHop: String, cookie: String?): WebResolverCapture {
        var url = firstHop
        repeat(8) {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Referer", pageUrl)
            connection.setRequestProperty("User-Agent", "SimBrowser/1.0")
            cookie?.let { connection.setRequestProperty("Cookie", it) }
            try {
                val code = connection.responseCode
                if (code in 301..308) {
                    url = URI(url).resolve(connection.getHeaderField("Location")).toString()
                    return@repeat
                }
                val disposition = connection.getHeaderField("Content-Disposition")
                val type = connection.contentType
                val captured = shouldCaptureResponse(
                    WebNavigationResponse(url, type, disposition, canRender = false, isDownload = true, acceptArchives = true),
                )
                assertTrue(captured, "the response at $url (HTTP $code, $type, $disposition) is a file the browser must capture")
                return WebResolverCapture(
                    url = url,
                    headers = captureHeaders(emptyMap(), "SimBrowser/1.0", pageUrl, cookie, sourceUrl = pageUrl, targetUrl = url),
                    sizeBytes = connection.getHeaderField("Content-Length")?.toLongOrNull(),
                    fileName = contentDispositionFileName(disposition),
                )
            } finally {
                connection.disconnect()
            }
        }
        throw AssertionError("redirect chain did not end")
    }

    private fun get(url: String): Pair<String, String?> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            val body = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            return body to connection.getHeaderField("Set-Cookie")?.substringBefore(';')
        } finally {
            connection.disconnect()
        }
    }

    private fun browserOn(pageUrl: String) = WebResolverBrowserState().also { it.currentUrl = { pageUrl } }

    // x1
    @Test
    fun x1_hubcloud_like_flow_captures_the_script_download_and_offers_play_and_download_in_the_app() {
        val landing = "${page.base}/drive/abc123"
        val video = fakeMkv(300_000)
        val zip = storedZip("Movie.2025.1080p.mkv", video)
        page.on("GET", "/drive/abc123") { _ ->
            SimReply(
                200,
                """<html><head><title>Movie.2025.1080p.mkv</title></head><body>
                   <p>The file comes inside a .zip. Resume is supported.</p>
                   <a id="dl" href="javascript:void(0)">Download</a>
                   <script>document.getElementById('dl').onclick=function(){ window.location.href='/go?t=9'; };</script>
                   </body></html>""",
                mapOf("Content-Type" to "text/html; charset=utf-8", "Set-Cookie" to "sid=zz; Path=/"),
            )
        }
        page.on("GET", "/go") { _ -> SimReply(302, "", mapOf("Location" to "${cdn.base}/hop?t=9")) }
        cdn.on("GET", "/hop") { _ -> SimReply(302, "", mapOf("Location" to "/dl/tok-77f3")) }
        serve(cdn, "/dl/tok-77f3", simFile(zip, "application/octet-stream", cookie = "sid=zz", referer = landing, disposition = "attachment; filename=\"Movie.2025.1080p.zip\""))

        val (html, cookie) = get(landing)
        val script = Regex("""location\.href\s*=\s*'([^']+)'""").find(html)?.groupValues?.get(1)
        val tapTarget = URI(landing).resolve(assertNotNull(script, "the page's Download button has a script target")).toString()
        val capture = navigateToCapture(landing, tapTarget, cookie)
        assertEquals("${cdn.base}/dl/tok-77f3", capture.url, "the 302 chain ended at the CDN file")
        assertEquals("Movie.2025.1080p.zip", capture.fileName)

        val recorded = Recorded()
        val store = MapStore()
        val controller = controller(recorded, HostFileMemory(store))
        controller.attach(browserOn(landing))
        controller.onCapture(capture)
        val state = controller.probed()
        val file = assertNotNull(state.files.singleOrNull(), "exactly the verified zip is offered: ${state.mirrors.map { it.url to it.status }}")
        assertEquals(MirrorKind.Archive, file.kind)
        assertTrue(file.supportsRange, "the CDN serves Range, so Play is possible")
        assertEquals(MirrorAction.Play, state.primary, "nothing remembered yet: a playable zip leads with Play")

        controller.play(file)
        waitFor("the player hand-off") { recorded.played.isNotEmpty() }
        val launch = recorded.played.single()
        assertTrue(launch.sourceUrl.startsWith("http://127.0.0.1:"), "the zip is played from the loopback archive server, not the CDN: ${launch.sourceUrl}")
        try {
            val head = fetchRange(launch.sourceUrl, "bytes=0-99")
            assertTrue(video.copyOfRange(0, 100).contentEquals(head), "the player reads the video inside the zip")
        } finally {
            ArchiveServers.release(launch.sourceUrl)
        }

        controller.download(file)
        waitFor("the download") { recorded.downloads.isNotEmpty() }
        val (url, headers, name) = recorded.downloads.single()
        assertEquals(capture.url, url)
        assertEquals("Movie.2025.1080p.zip", name)
        assertEquals("sid=zz", headers["Cookie"])
        assertEquals(landing, headers["Referer"])
    }

    // x1b
    @Test
    fun x1b_a_target_blank_link_and_a_longer_302_chain_end_in_the_same_capture() {
        val landing = "${page.base}/file/77"
        val zip = storedZip("Show.S01E01.mkv", fakeMkv(50_000))
        page.on("GET", "/file/77") { _ ->
            SimReply(200, """<a href="/redir/a" target="_blank" rel="noopener">Download</a>""", mapOf("Content-Type" to "text/html", "Set-Cookie" to "sid=b1; Path=/"))
        }
        page.on("GET", "/redir/a") { _ -> SimReply(302, "", mapOf("Location" to "${cdn.base}/r1")) }
        cdn.on("GET", "/r1") { _ -> SimReply(302, "", mapOf("Location" to "/r2")) }
        cdn.on("GET", "/r2") { _ -> SimReply(301, "", mapOf("Location" to "/files/Show.S01E01.zip")) }
        serve(cdn, "/files/Show.S01E01.zip", simFile(zip, "application/zip", cookie = "sid=b1", referer = landing))

        val (html, cookie) = get(landing)
        val href = assertNotNull(Regex("""href="([^"]+)"[^>]*target="_blank"""").find(html)).groupValues[1]
        val capture = navigateToCapture(landing, URI(landing).resolve(href).toString(), cookie)
        assertEquals("${cdn.base}/files/Show.S01E01.zip", capture.url)

        val recorded = Recorded()
        val controller = controller(recorded, HostFileMemory(MapStore()))
        controller.attach(browserOn(landing))
        controller.onCapture(capture)
        val file = assertNotNull(controller.probed().files.singleOrNull())
        assertEquals("Show.S01E01.zip", file.fileName)
        assertEquals(MirrorKind.Archive, file.kind)
    }

    // x2
    @Test
    fun x2_an_external_stream_link_goes_to_the_in_app_browser_and_never_to_openUri() {
        val browser = ArrayList<String>()
        val system = ArrayList<String>()
        val link = "https://hubcloud.mov/drive/abc123"

        assertTrue(openStreamWebLink(link, WebLinkTarget.NuvioBrowser, { browser += it }, { system += it; true }))
        assertEquals(listOf(link), browser)
        assertTrue(system.isEmpty(), "openUri is never called for a web link: $system")

        browser.clear()
        assertTrue(openStreamWebLink("http://files.example/x", WebLinkTarget.NuvioBrowser, { browser += it }, { system += it; true }))
        assertEquals(listOf("http://files.example/x"), browser)
        assertTrue(system.isEmpty())

        // "Open web links in: External browser" keeps the old behaviour on purpose.
        browser.clear()
        openStreamWebLink(link, WebLinkTarget.External, { browser += it }, { system += it; true })
        assertTrue(browser.isEmpty())
        assertEquals(listOf(link), system)

        // Other schemes are not web pages: they go to the system whichever way the setting points.
        browser.clear()
        system.clear()
        for (other in listOf("nuvio://play?id=1", "magnet:?xt=urn:btih:abc", "intent://x#Intent;end", "vlc://http://a/b.mkv")) {
            openStreamWebLink(other, WebLinkTarget.NuvioBrowser, { browser += it }, { system += it; true })
        }
        assertTrue(browser.isEmpty(), "non-web schemes never open the browser: $browser")
        assertEquals(4, system.size)

        // The app's real call site goes through the router.
        val source = File(System.getProperty("user.dir"), "src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt").readText()
        val body = source.substringAfter("fun openExternalStreamUrl(url: String): Boolean").substringBefore("suspend fun launchCloudLibraryFile")
        assertTrue("openStreamWebLink(" in body, "openExternalStreamUrl routes through openStreamWebLink")
        assertTrue("WebResolverHost.findDirectLink(" in body, "web links go to the automatic finder, then the in-app browser")
        assertFalse(Regex("""=\s*runCatching\s*\{\s*uriHandler\.openUri""").containsMatchIn(body), "no unconditional openUri in the stream path")
    }

    // x3
    @Test
    fun x3_the_sites_file_kind_and_the_last_action_are_remembered_and_lead_next_time() {
        val landing = "${page.base}/drive/xyz"
        val zip = storedZip("a.mkv", fakeMkv(20_000))
        serve(cdn, "/dl/one", simFile(zip, "application/octet-stream", disposition = "attachment; filename=\"One.zip\""))
        val capture = WebResolverCapture("${cdn.base}/dl/one", mapOf("Referer" to landing), fileName = "One.zip")
        val store = MapStore()

        val first = Recorded()
        val c1 = controller(first, HostFileMemory(store))
        c1.attach(browserOn(landing))
        c1.onCapture(capture)
        val s1 = c1.probed()
        assertEquals(MirrorAction.Play, s1.primary, "default for a playable zip")
        assertEquals(MirrorKind.Archive, HostFileMemory(store).entry(landing)?.kind, "the kind (a video inside a ZIP) is remembered for the host")
        assertNull(HostFileMemory(store).entry(landing)?.action, "no action yet")

        c1.download(s1.files.single())
        waitFor("download call") { first.downloads.isNotEmpty() }
        assertEquals(MirrorAction.Download, HostFileMemory(store).entry(landing)?.action)

        // A new controller (a new session, same storage) leads with Download for this host, not for another one.
        val second = Recorded()
        val c2 = controller(second, HostFileMemory(store))
        c2.attach(browserOn(landing))
        c2.onCapture(capture)
        assertEquals(MirrorAction.Download, c2.probed().primary)

        val third = Recorded()
        val c3 = controller(third, HostFileMemory(store))
        c3.attach(browserOn("${page.base.replace("127.0.0.1", "127.0.0.3")}/other"))
        c3.onCapture(capture)
        assertEquals(MirrorAction.Play, c3.probed().primary, "another site is unaffected")

        // Choosing Play later flips it back.
        val proxied = ArrayList<String>()
        val fourth = Recorded()
        val c4 = BrowserMirrorController(
            scope = CoroutineScope(Dispatchers.Default), http = platformMirrorProbeHttp,
            actions = fourth.actions { url, _, _ -> proxied += url; "http://127.0.0.1:1/x" },
            memory = HostFileMemory(store), hiddenTier = null,
        )
        c4.attach(browserOn(landing))
        c4.onCapture(capture)
        val s4 = c4.probed()
        c4.play(s4.files.single())
        waitFor("play call") { fourth.played.isNotEmpty() }
        assertEquals(MirrorAction.Play, HostFileMemory(store).entry(landing)?.action)
        assertEquals(1, proxied.size)
    }

    // x4
    @Test
    fun x4_a_virtual_zip64_over_5_gb_plays_and_seeks_past_4_gib_through_proxied() {
        val zip = VirtualZip64(padSize = 4_400_000_000L, videoSize = 600_000_000L)
        assertTrue(zip.total > 5_000_000_000L, "the sim zip is over 5 GB: ${zip.total}")
        assertTrue(zip.head2Offset > 0xFFFF_FFFFL, "the video entry's local header sits beyond 4 GiB")
        val ranges = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val handler: (SimRequest) -> SimReply = { request ->
            val common = mapOf("Content-Type" to "application/zip", "Accept-Ranges" to "bytes", "Content-Disposition" to "attachment; filename=\"Big.zip\"")
            if (request.method == "HEAD") {
                SimReply(200, headers = common + ("Content-Length" to zip.total.toString()))
            } else {
                val range = Regex("""bytes=(\d+)-(\d*)""").matchEntire(request.header("range").orEmpty().trim())
                if (range == null) {
                    SimReply(416, "range needed")
                } else {
                    val from = range.groupValues[1].toLong()
                    val asked = range.groupValues[2].toLongOrNull() ?: (zip.total - 1)
                    val to = minOf(asked, zip.total - 1, from + 16L * 1024 * 1024 - 1)
                    ranges += from
                    SimReply(206, bytes = zip.read(from, to), headers = common + ("Content-Range" to "bytes $from-$to/${zip.total}"))
                }
            }
        }
        cdn.on("GET", "/big.php", handler)
        cdn.on("HEAD", "/big.php", handler)
        val url = "${cdn.base}/big.php?id=1"
        val mirror = runBlocking {
            withTimeout(60_000) {
                probeAllCandidates(listOf(url), emptyMap(), "${page.base}/p", { null }, "SimBrowser/1.0", platformMirrorProbeHttp)
            }
        }.single()
        assertTrue(mirror.alive && mirror.kind == MirrorKind.Archive && mirror.supportsRange, mirror.deadReason)
        assertEquals(zip.total, mirror.sizeBytes, "the size comes from Content-Range, as a Long")
        ranges.clear()

        val loopback = assertNotNull(
            runBlocking { withTimeout(120_000) { ArchiveStreamGate.proxied(mirror.url, mirror.headers, mirror.fileName) } },
            "the Zip64 zip is served from a loopback address",
        )
        try {
            fun expect(from: Long, count: Int) {
                val got = fetchRange(loopback, "bytes=$from-${from + count - 1}")
                assertEquals(count, got.size, "bytes $from..: length")
                for (i in 0 until count) assertEquals(zip.videoByte(from + i), got[i], "video byte ${from + i}")
            }
            expect(0, 100)
            expect(300_000_000L, 1000)
            expect(zip.videoSize - 100, 100)
        } finally {
            ArchiveServers.release(loopback)
        }
        assertTrue(ranges.any { it > 0xFFFF_FFFFL }, "the CDN was asked for archive offsets beyond 4 GiB: $ranges")
    }


    // ---- automatic search (USER UPDATE: automate first). The hidden WebView is device-only; its DOM is scripted here, everything it
    // ---- triggers (redirects, the CDN, the strict check, the controller) is real HTTP and real Nuvio code.

    private class FakePage(
        val url: String,
        var controls: List<ClickControl>,
        var scanText: String = "",
        val onClick: (ClickControl, FakePage) -> Unit = { _, _ -> },
    ) : AutoPage {
        val clicked = ArrayList<String>()
        val pending = java.util.concurrent.ConcurrentLinkedQueue<WebResolverCapture>()
        @Volatile var current = url
        override val userAgent: String = "SimBrowser/1.0"
        override suspend fun scan() = scanText
        override suspend fun controls() = controls
        override suspend fun click(control: ClickControl) { clicked += control.text; onClick(control, this) }
        override suspend fun currentUrl() = current
        override suspend fun cookie(url: String): String? = "sid=zz"
        override fun takeCaptures(): List<WebResolverCapture> = generateSequence { pending.poll() }.toList()
    }

    private fun find(page: FakePage, adBlock: AdBlockList? = null, recipes: HostRecipes) = runBlocking {
        withTimeout(60_000) {
            autoFindDirectLink(page.url, page, platformMirrorProbeHttp, adBlock, recipes, budgetMs = 20_000, loadWaitMs = 400, settleMs = 400, pollMs = 50)
        }
    }

    /** A landing page whose Download button runs a script: 302 hop, then the CDN zip with cookie + Referer checks. */
    private fun hubcloudSite(landing: String): FakePage {
        val zip = storedZip("Movie.mkv", fakeMkv(40_000))
        page.on("GET", "/go") { _ -> SimReply(302, "", mapOf("Location" to "${cdn.base}/dl/t1")) }
        serve(cdn, "/dl/t1", simFile(zip, "application/octet-stream", cookie = "sid=zz", referer = landing, disposition = "attachment; filename=\"Movie.zip\""))
        return FakePage(landing, listOf(ClickControl(0, "Generate Link", null), ClickControl(1, "Download", null))) { control, fake ->
            // Only the Download button runs the script; "Generate Link" is a decoy that changes nothing.
            if (control.text == "Download") fake.pending += navigateToCapture(landing, "${page.base}/go", "sid=zz")
        }
    }

    // y1
    @Test
    fun y1_auto_click_flow_resolves_with_no_user_step_and_lands_on_the_play_download_sheet() {
        val landing = "${page.base}/drive/auto1"
        page.on("GET", "/drive/auto1") { _ -> SimReply.html("<html>Download</html>") }
        val fake = hubcloudSite(landing)
        val recorded = Recorded()
        val controller = BrowserMirrorController(
            scope = CoroutineScope(Dispatchers.Default), http = platformMirrorProbeHttp, actions = recorded.actions(),
            memory = HostFileMemory(MapStore()), hiddenTier = null,
            autoResolve = { url -> autoFindDirectLink(url, fake, platformMirrorProbeHttp, null, HostRecipes(MapStore()), budgetMs = 20_000, loadWaitMs = 300, settleMs = 600, pollMs = 50) },
        )
        controller.findDirectLink(landing)
        assertTrue(controller.state.value.finding, "the sheet starts on Finding direct link")
        waitFor("the search to end") { !controller.state.value.finding }
        val state = controller.state.value
        assertNull(state.findFailure, "no failure: ${state.findFailure}")
        val file = assertNotNull(state.files.singleOrNull(), "a verified file with no user step: ${state.mirrors}")
        assertEquals(MirrorKind.Archive, file.kind)
        assertEquals("Movie.zip", file.fileName)
        assertEquals(listOf("Generate Link", "Download"), fake.clicked, "pressed by the app, two steps, nothing by the person")
        assertEquals(MirrorAction.Play, state.primary)
    }

    // y2
    @Test
    fun y2_a_captcha_page_falls_back_to_open_in_browser_with_the_page_url() {
        val landing = "${page.base}/drive/captcha"
        val fake = FakePage(landing, listOf(ClickControl(0, "Download", null)), scanText = "T\tVerify\nF\thcaptcha\t300\t80\t1\t0")
        val opened = ArrayList<String>()
        val controller = BrowserMirrorController(
            scope = CoroutineScope(Dispatchers.Default), http = platformMirrorProbeHttp,
            actions = MirrorActions(openBrowser = { opened += it }, profileId = { 1 }),
            memory = HostFileMemory(MapStore()), hiddenTier = null,
            autoResolve = { url -> autoFindDirectLink(url, fake, platformMirrorProbeHttp, null, HostRecipes(MapStore()), loadWaitMs = 200, settleMs = 200, pollMs = 50) },
        )
        // The page is a 404 for the plain probe, so only the hidden page is left.
        controller.findDirectLink(landing)
        waitFor("the search to end") { !controller.state.value.finding }
        val state = controller.state.value
        assertEquals(FindFailure.Challenge, state.findFailure)
        assertEquals(landing, state.openUrl)
        assertTrue(state.files.isEmpty())
        assertTrue(fake.clicked.isEmpty(), "a bot check is never clicked through")
        controller.openInBrowser()
        assertEquals(listOf(landing), opened, "Open in browser loads the same page in the visible browser")
        assertFalse(controller.state.value.sheetOpen)
    }

    // y3
    @Test
    fun y3_a_button_named_download_that_leads_to_an_ad_host_is_never_clicked() {
        val landing = "${page.base}/drive/ads"
        val ads = AdBlockList.parse("ads.evil.example\n")
        val fake = FakePage(
            landing,
            listOf(ClickControl(0, "Download", "https://ads.evil.example/click?id=1"), ClickControl(1, "Direct Download", "https://cdn.evil.example.ads.evil.example/x")),
        )
        val result = find(fake, ads, HostRecipes(MapStore()))
        assertTrue(fake.clicked.isEmpty(), "ad-host buttons were pressed: ${fake.clicked}")
        assertTrue(result is AutoResult.Failed && result.reason == FindFailure.NothingFound, "nothing else to press: $result")
        // With a clean control next to the ad one, only the clean one is pressed.
        val mixed = FakePage(landing, listOf(ClickControl(0, "Download", "https://ads.evil.example/c"), ClickControl(1, "Download Now", null)))
        find(mixed, ads, HostRecipes(MapStore()))
        assertEquals(listOf("Download Now"), mixed.clicked)
    }

    // y4
    @Test
    fun y4_the_recipe_that_worked_is_remembered_and_the_second_run_needs_fewer_steps() {
        val landing = "${page.base}/drive/recipe"
        val store = MapStore()
        val first = hubcloudSite(landing)
        val r1 = find(first, null, HostRecipes(store))
        assertTrue(r1 is AutoResult.Found, "first run resolves: $r1")
        assertEquals(2, (r1 as AutoResult.Found).steps, "the decoy costs a step the first time: ${first.clicked}")
        assertEquals("Download", HostRecipes(store).get(landing), "the control that led to the file is remembered for the host")

        val second = hubcloudSite(landing)
        val r2 = find(second, null, HostRecipes(store))
        assertTrue(r2 is AutoResult.Found, "second run resolves: $r2")
        assertEquals(1, (r2 as AutoResult.Found).steps, "recipe tried first: one step")
        assertEquals(listOf("Download"), second.clicked)
    }

    private fun fetchRange(url: String, range: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Range", range)
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            assertEquals(206, connection.responseCode, "Range $range")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * A stored (uncompressed) Zip64 zip made up on the fly: a [padSize] filler entry first, then "film.mkv" of [videoSize]
 * bytes, so the video's local header and data lie beyond 4 GiB. Entry sizes and offsets are in the Zip64 extra fields
 * (0xFFFFFFFF in the fixed ones) and the end of the directory is a Zip64 end record plus locator. Nothing is stored:
 * [read] builds any byte range.
 */
internal class VirtualZip64(private val padSize: Long, val videoSize: Long) {
    private val padName = "pad.bin"
    private val videoName = "film.mkv"

    fun videoByte(index: Long): Byte = when (index) {
        0L -> 0x1A
        1L -> 0x45
        2L -> 0xDF.toByte()
        3L -> 0xA3.toByte()
        else -> ((index * 31) % 253).toByte()
    }

    private val padCrc = CRC32().also { crc ->
        val zeros = ByteArray(1 shl 20)
        var left = padSize
        while (left > 0) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            crc.update(zeros, 0, n)
            left -= n
        }
    }.value

    private val videoCrc = CRC32().also { crc ->
        val chunk = ByteArray(1 shl 20)
        var at = 0L
        while (at < videoSize) {
            val n = minOf(videoSize - at, chunk.size.toLong()).toInt()
            for (i in 0 until n) chunk[i] = videoByte(at + i)
            crc.update(chunk, 0, n)
            at += n
        }
    }.value

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun localHeader(name: String, size: Long, crc: Long): ByteArray {
        val nameBytes = name.toByteArray()
        val b = le(30 + nameBytes.size + 20)
        b.putInt(0x04034b50).putShort(45).putShort(0).putShort(0).putShort(0).putShort(0x21)
        b.putInt(crc.toInt()).putInt(-1).putInt(-1).putShort(nameBytes.size.toShort()).putShort(20)
        b.put(nameBytes)
        b.putShort(1).putShort(16).putLong(size).putLong(size)
        return b.array()
    }

    private val head1 = localHeader(padName, padSize, padCrc)
    private val head2 = localHeader(videoName, videoSize, videoCrc)
    private val padStart = head1.size.toLong()
    val head2Offset = padStart + padSize
    private val videoStart = head2Offset + head2.size
    private val directoryOffset = videoStart + videoSize

    private fun centralRecord(name: String, size: Long, crc: Long, offset: Long): ByteArray {
        val nameBytes = name.toByteArray()
        val b = le(46 + nameBytes.size + 28)
        b.putInt(0x02014b50).putShort(45).putShort(45).putShort(0).putShort(0).putShort(0).putShort(0x21)
        b.putInt(crc.toInt()).putInt(-1).putInt(-1).putShort(nameBytes.size.toShort()).putShort(28)
        b.putShort(0).putShort(0).putShort(0).putInt(0).putInt(-1)
        b.put(nameBytes)
        b.putShort(1).putShort(24).putLong(size).putLong(size).putLong(offset)
        return b.array()
    }

    private val tail: ByteArray = run {
        val directory = centralRecord(padName, padSize, padCrc, 0L) + centralRecord(videoName, videoSize, videoCrc, head2Offset)
        val zip64EndOffset = directoryOffset + directory.size
        val end64 = le(56).putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            .putLong(2).putLong(2).putLong(directory.size.toLong()).putLong(directoryOffset).array()
        val locator = le(20).putInt(0x07064b50).putInt(0).putLong(zip64EndOffset).putInt(1).array()
        val end = le(22).putInt(0x06054b50).putShort(0).putShort(0).putShort(-1).putShort(-1).putInt(-1).putInt(-1).putShort(0).array()
        directory + end64 + locator + end
    }

    val total: Long = directoryOffset + tail.size

    /** Bytes [from]..[toInclusive] of the zip. */
    fun read(from: Long, toInclusive: Long): ByteArray {
        val out = ByteArray((toInclusive - from + 1).toInt())
        fun fill(regionStart: Long, regionEnd: Long, source: (Long) -> Byte) {
            val a = maxOf(from, regionStart)
            val b = minOf(toInclusive, regionEnd - 1)
            var at = a
            while (at <= b) {
                out[(at - from).toInt()] = source(at - regionStart)
                at++
            }
        }
        fill(0, padStart) { head1[it.toInt()] }
        // The filler is zeros: the array is already zero there.
        fill(head2Offset, videoStart) { head2[it.toInt()] }
        fill(videoStart, directoryOffset, ::videoByte)
        fill(directoryOffset, total) { tail[it.toInt()] }
        return out
    }
}

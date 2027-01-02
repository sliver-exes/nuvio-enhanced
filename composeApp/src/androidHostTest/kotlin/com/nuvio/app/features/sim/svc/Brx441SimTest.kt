package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.MirrorActions
import com.nuvio.app.features.browser.ProbedMirror
import com.nuvio.app.features.browser.mirrorCandidatesFromScan
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.probeAllCandidates
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.fork.PopupAction
import com.nuvio.app.features.fork.SingleFlight
import com.nuvio.app.features.fork.StreamLinkKind
import com.nuvio.app.features.fork.StreamProbeScheduler
import com.nuvio.app.features.fork.popupAction
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.webresolver.WebResolverCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * BRX-441: the in-app browser's new dialog, single-flight and ad rules, against a local fake page.
 * 127.0.0.1 is the page (an overlay ad, two working links, a 403 link, an ad popup target), 127.0.0.2 the ad network.
 * The real probe client, the real controller and the shipped ad lists run; the web view that finds the links is
 * device-only, so the page scan result and the popup addresses are fed in as text. The overlay-hiding script runs in
 * a real browser in scripts/browser-sim/cosmetic-check.py (it needs Chromium, so it is not part of this JVM run).
 */
class Brx441SimTest {
    private lateinit var page: SimServer
    private lateinit var adnet: SimServer

    @Before
    fun setUp() {
        page = SimServer("127.0.0.1")
        adnet = SimServer("127.0.0.2")
    }

    @After
    fun tearDown() {
        page.close()
        adnet.close()
    }

    private val mp4 = fakeMp4(4096)

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun fakePage() {
        page.on("GET", "/post") {
            SimReply.html(
                """<html><body><a href="/files/a.mp4">Download server 1</a><a href="/files/b.mp4">Download server 2</a>
                   <a href="/files/locked.mp4">Download server 3</a>
                   <div id="ad" style="position:fixed;bottom:0"><span>Ad</span><a href="http://127.0.0.2/ad">Learn more</a></div></body></html>""",
            )
        }
        for (name in listOf("a", "b")) {
            page.on("GET", "/files/$name.mp4", simFile(mp4))
            page.on("HEAD", "/files/$name.mp4", simFile(mp4))
        }
        page.on("GET", "/files/locked.mp4") { SimReply(403, "denied") }
    }

    private fun probed(vararg paths: String): List<ProbedMirror> = runBlocking {
        withTimeout(60_000) {
            probeAllCandidates(
                candidates = paths.map { page.base + it },
                pageHeaders = emptyMap(),
                pageUrl = "${page.base}/post",
                cookieFor = { null },
                userAgent = "SimBrowser/1.0",
                http = platformMirrorProbeHttp,
            )
        }
    }

    private fun controller(actions: MirrorActions) = BrowserMirrorController(
        scope = CoroutineScope(Dispatchers.Default),
        http = platformMirrorProbeHttp,
        actions = actions,
        flights = SingleFlight(now = { System.currentTimeMillis() }),
        playFlights = SingleFlight(now = { System.currentTimeMillis() }),
        hiddenTier = null,
    )

    // 3 rapid taps = 1 download (item 6)
    @Test
    fun x1_three_rapid_download_taps_start_exactly_one_download() {
        fakePage()
        val mirror = probed("/files/a.mp4").single()
        val started = AtomicInteger(0)
        val ctl = controller(MirrorActions(
            download = { _, _, _ -> started.incrementAndGet(); Thread.sleep(300); DownloadEnqueueResult.Queued },
            profileId = { 1 },
        ))
        val go = CountDownLatch(1)
        val taps = List(3) { thread { go.await(); ctl.download(mirror) } }
        go.countDown()
        taps.forEach { it.join() }
        waitFor("the one download to be queued") { started.get() >= 1 && ctl.state.value.busy == null }
        Thread.sleep(400)
        assertEquals(1, started.get(), "three taps, one download")
        assertEquals(1, page.requestsTo("GET", "/files/a.mp4").size - 1, "one probe and one re-check before the tap, none per extra tap: ${page.answered}")
    }

    @Test
    fun x2_the_dialog_is_busy_until_the_download_is_queued_then_free_again() {
        fakePage()
        val mirror = probed("/files/a.mp4").single()
        val release = CountDownLatch(1)
        val ctl = controller(MirrorActions(
            download = { _, _, _ -> release.await(); DownloadEnqueueResult.Queued },
            profileId = { 1 },
        ))
        ctl.download(mirror)
        waitFor("busy") { ctl.state.value.busy != null }
        assertEquals("download", ctl.state.value.busy!!.action.name.lowercase())
        // another link cannot start while this one works
        ctl.download(probed("/files/b.mp4").single())
        release.countDown()
        waitFor("free") { ctl.state.value.busy == null }
        assertEquals(com.nuvio.app.features.browser.MirrorNotice.DownloadQueued, ctl.state.value.notice)
    }

    @Test
    fun x3_three_rapid_play_taps_open_the_player_once() {
        fakePage()
        val mirror = probed("/files/a.mp4").single()
        val launches = ArrayList<PlayerLaunch>()
        val ctl = controller(MirrorActions(play = { synchronized(launches) { launches += it }; Thread.sleep(200); true }, profileId = { 1 }))
        repeat(3) { ctl.play(mirror) }
        waitFor("play") { launches.isNotEmpty() && ctl.state.value.busy == null }
        Thread.sleep(300)
        assertEquals(1, launches.size)
    }

    // popups and overlay ads (item 5)
    @Test
    fun x4_popups_from_the_fake_page_never_open_a_page() {
        val list = AdBlockList.parse(File("src/commonMain/composeResources/files/adblock/hosts.txt").readText() + "\n" +
            File("src/commonMain/composeResources/files/adblock/hosts-adservers.txt").readText())
        val pageUrl = "${page.base}/post"
        // The ad network of the fake page is not on any list (as a fresh push network is not): it is another site, so a candidate only.
        assertEquals(PopupAction.Candidate, popupAction("${adnet.base}/pop", pageUrl, pageUrl, list))
        // A listed network is dropped outright; a listed host behind a file name still is.
        assertEquals(PopupAction.Drop, popupAction("https://adsterraserver.com/x", pageUrl, pageUrl, list))
        assertEquals(PopupAction.Drop, popupAction("https://profitablecpmratenetwork.com/a.mp4", pageUrl, pageUrl, list))
        // A file from another host is a candidate for the dialog; a link of the page's own site opens.
        assertEquals(PopupAction.FileCandidate, popupAction("${adnet.base}/files/movie.mkv", pageUrl, pageUrl, list))
        assertEquals(PopupAction.LoadHere, popupAction("${page.base}/post/2", pageUrl, pageUrl, list))
    }

    @Test
    fun x5_a_silent_popup_candidate_is_counted_but_does_not_open_the_dialog_and_an_ad_page_is_not_listed_as_a_file() {
        fakePage()
        adnet.on("GET", "/pop") { SimReply.html("<html><body>Win a prize</body></html>") }
        val ctl = controller(MirrorActions(profileId = { 1 }))
        ctl.onCapture(WebResolverCapture("${adnet.base}/pop", emptyMap(), silent = true))
        assertEquals(1, ctl.state.value.candidateCount)
        assertFalse(ctl.state.value.sheetOpen, "a popup link never pops the dialog by itself")
        ctl.onCapture(WebResolverCapture("${page.base}/files/b.mp4", emptyMap(), fileName = "b.mp4"))
        assertTrue(ctl.state.value.sheetOpen)
        waitFor("probed") { !ctl.state.value.probing }
        assertEquals(listOf("b.mp4"), ctl.state.value.files.map { it.fileName }, "only the verified file is a working link")
        assertTrue(ctl.state.value.pages.isEmpty(), "the popup's page is never listed as a page to open")
        assertTrue(adnet.requestsTo("GET", "/pop").all { it.header("cookie") == null && it.header("referer") == null }, "a popup link is looked at without cookies or Referer")
    }

    @Test
    fun x6_the_scan_of_the_fake_page_offers_two_links_and_leaves_the_overlay_ad_out() {
        fakePage()
        val scan = "A\t${page.base}/files/a.mp4\nA\t${page.base}/files/b.mp4\nA\thttp://googleadservices.com/ad\nA\t${adnet.base}/ad\nT\tfake"
        val candidates = mirrorCandidatesFromScan(scan, "${page.base}/post")
        assertTrue("${page.base}/files/a.mp4" in candidates && "${page.base}/files/b.mp4" in candidates, candidates.toString())
        assertFalse(candidates.any { "googleadservices" in it })
    }

    @Test
    fun x7_the_shipped_lists_cover_push_networks_the_old_list_missed_and_no_file_host() {
        val old = AdBlockList.parse(File("src/commonMain/composeResources/files/adblock/hosts.txt").readText())
        val servers = File("src/commonMain/composeResources/files/adblock/hosts-adservers.txt").readText()
        val both = AdBlockList.parse(File("src/commonMain/composeResources/files/adblock/hosts.txt").readText() + "\n" + servers)
        assertTrue(servers.contains("EasyList") && servers.contains("GPL") && servers.contains("AdGuard"))
        assertTrue(both.size > 50_000, "hosts: ${both.size}")
        listOf(
            "adsterraserver.com", "profitablecpmratenetwork.com", "effectivegatecpm.com", "highperformanceformat.com",
            "popads.media", "clickadu.tech", "hilltopads.com", "tsyndicate.com", "propellerads.tech",
        ).forEach {
            assertFalse(old.isListedHost(it), "the AdAway list alone missed $it")
            assertTrue(both.isListedHost(it), "both lists block $it")
        }
        listOf("mediafire.com", "mega.nz", "gofile.io", "pixeldrain.com", "drive.google.com", "github.com", "archive.org", "dropbox.com", "cdn.discordapp.com")
            .forEach { assertFalse(both.isListedHost(it), it) }
        assertTrue(both.contentRuleCount() < com.nuvio.app.features.browser.IOS_MAX_CONTENT_RULES)
    }

    // stream probe (item 16)
    private fun stream(url: String) = StreamItem(name = "S", url = url, addonName = "A", addonId = "A")

    @Test
    fun x8_the_stream_probe_tags_a_403_reads_two_kilobytes_and_leaves_resolve_endpoints_alone() = runBlocking {
        // 127.0.0.1 is a loopback address (the on-device servers) and is never probed; 127.0.0.2 stands for a remote host.
        val remote = adnet
        remote.on("GET", "/files/a.mp4", simFile(mp4))
        remote.on("GET", "/files/locked.mp4") { SimReply(403, "denied") }
        remote.on("GET", "/files/page.html") { SimReply.html("<html><body>mirror page</body></html>") }
        remote.on("GET", "/resolve/rd/KEY/hash/0/file.mkv") { SimReply(200, "should never be asked") }
        val scheduler = StreamProbeScheduler(now = { System.currentTimeMillis() })
        val ok = scheduler.probe(stream("${remote.base}/files/a.mp4"))
        val locked = scheduler.probe(stream("${remote.base}/files/locked.mp4"))
        val html = scheduler.probe(stream("${remote.base}/files/page.html"))
        val resolve = scheduler.probe(stream("${remote.base}/resolve/rd/KEY/hash/0/file.mkv"))
        assertEquals(StreamLinkKind.File, ok?.kind)
        assertEquals(403, locked?.httpStatus)
        assertEquals(StreamLinkKind.Dead, locked?.kind)
        assertEquals(StreamLinkKind.Page, html?.kind)
        assertEquals(null, resolve)
        assertEquals(0, remote.requests.count { it.path.startsWith("/resolve") }, "an addon resolve endpoint is never asked")
        assertEquals("bytes=0-2047", remote.requestsTo("GET", "/files/a.mp4").single().header("range"), "a tiny Range GET")
        scheduler.probe(stream("${remote.base}/files/a.mp4"))
        assertEquals(1, remote.requestsTo("GET", "/files/a.mp4").size, "the second look is cached")
    }

    @Test
    fun x9_a_link_that_refuses_head_and_a_bare_request_is_not_tagged_but_a_real_block_is() = runBlocking {
        val remote = adnet
        val agent = java.util.concurrent.atomic.AtomicReference<String?>()
        // Refuses HEAD, any request without the link's own Referer, and the library's own agent; serves the real playback request.
        remote.on("HEAD", "/v/hub.mkv") { SimReply(403, "no head") }
        remote.on("GET", "/v/hub.mkv") { request ->
            agent.set(request.header("user-agent"))
            when {
                request.header("referer") != "https://hub.example/" -> SimReply(403, "hotlink")
                request.header("user-agent")?.startsWith("Mozilla/") != true -> SimReply(403, "agent")
                else -> simFile(mp4).invoke(request)
            }
        }
        remote.on("GET", "/v/real.mkv") { SimReply(403, "always") }
        remote.on("GET", "/v/gone.mkv") { SimReply(404, "gone") }
        val scheduler = StreamProbeScheduler(now = { System.currentTimeMillis() })
        val hub = StreamItem(
            name = "S", url = "${remote.base}/v/hub.mkv", addonName = "A", addonId = "A",
            behaviorHints = com.nuvio.app.features.streams.StreamBehaviorHints(
                proxyHeaders = com.nuvio.app.features.streams.StreamProxyHeaders(request = mapOf("Referer" to "https://hub.example/")),
            ),
        )
        val hubResult = scheduler.probe(hub)
        assertEquals(StreamLinkKind.File, hubResult?.kind, "the playback request gets a file: no tag")
        assertTrue(agent.get()!!.startsWith("Mozilla/"), "the probe sent a browser agent, as the player does")
        assertEquals(0, remote.requests.count { it.method == "HEAD" }, "never HEAD")
        val real = scheduler.probe(stream("${remote.base}/v/real.mkv"))
        assertEquals(StreamLinkKind.Dead, real?.kind, "a link that refuses every ask is tagged")
        assertEquals(403, real?.httpStatus)
        assertEquals(3, remote.requestsTo("GET", "/v/real.mkv").size, "browser agent, player fallback agent, then the backoff ask")
        assertEquals(404, scheduler.probe(stream("${remote.base}/v/gone.mkv"))?.httpStatus)
        assertEquals(1, remote.requestsTo("GET", "/v/gone.mkv").size, "a 404 is not asked again")
    }
}

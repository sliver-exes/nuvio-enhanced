package com.nuvio.app.features.fork

import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.MirrorProbeHttp
import com.nuvio.app.features.browser.MirrorReply
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.streams.StreamClientResolve
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Brx441Test {
    // ---- popups ------------------------------------------------------------------------------------------------------

    private val ads = AdBlockList.parse("adnet.example\npush.tracker.example\n")
    private val page = "https://films.example/bgmi/"

    private fun popup(target: String?) = popupAction(target, page, page, ads)

    @Test
    fun aListedAdPopupIsDropped() {
        assertEquals(PopupAction.Drop, popup("https://adnet.example/click?id=1"))
        assertEquals(PopupAction.Drop, popup("https://sub.push.tracker.example/x"))
    }

    @Test
    fun nonWebAndEmptyPopupsAreDropped() {
        assertEquals(PopupAction.Drop, popup(null))
        assertEquals(PopupAction.Drop, popup(""))
        assertEquals(PopupAction.Drop, popup("intent://scan/#Intent;scheme=zxing;end"))
        assertEquals(PopupAction.Drop, popup("market://details?id=com.x"))
    }

    @Test
    fun aPopupToAnotherSiteIsNeverAPageOnlyACandidate() {
        assertEquals(PopupAction.Candidate, popup("https://other-site.example/landing"))
        assertEquals(PopupAction.Candidate, popup("https://mirror.example/dl.php?id=9"))
    }

    @Test
    fun aPopupThatLooksLikeAFileIsACandidateForTheDialog() {
        assertEquals(PopupAction.FileCandidate, popup("https://cdn.other.example/files/movie.mkv"))
        assertEquals(PopupAction.FileCandidate, popup("https://cdn.other.example/files/movie.zip?token=1"))
        assertEquals(PopupAction.FileCandidate, popup("https://cdn.other.example/list.m3u8"))
    }

    @Test
    fun aLinkOfThisSiteOpensHere() {
        assertEquals(PopupAction.LoadHere, popup("https://films.example/bgmi/part2"))
        assertEquals(PopupAction.LoadHere, popup("https://dl.films.example/get"))
    }

    @Test
    fun anAdHostPopupThatLooksLikeAFileIsStillDropped() {
        assertEquals(PopupAction.Drop, popup("https://adnet.example/x.mp4"))
    }

    // ---- ad lists ----------------------------------------------------------------------------------------------------

    @Test
    fun twoListsJoinIntoOneSet() {
        val merged = AdBlockList.parse("one.example\n" + "\n" + "# list two\ntwo.example\n")
        assertEquals(2, merged.size)
        assertTrue(merged.isListedHost("x.two.example"))
        assertFalse(merged.isListedHost("three.example"))
    }

    // ---- single flight -----------------------------------------------------------------------------------------------

    @Test
    fun threeTapsAreOneStartAndTheKeyComesBackAfterRelease() {
        var clock = 1_000L
        val flights = SingleFlight(now = { clock }, holdMs = 5_000L)
        val taps = List(3) { flights.tryAcquire("u:https://h.example/f.zip") }
        assertEquals(listOf(true, false, false), taps)
        flights.release("u:https://h.example/f.zip")
        assertTrue(flights.tryAcquire("u:https://h.example/f.zip"))
    }

    @Test
    fun aHeldKeyExpiresSoAFailedStartCanBeRetried() {
        var clock = 0L
        val flights = SingleFlight(now = { clock }, holdMs = 5_000L)
        assertTrue(flights.tryAcquire("k"))
        clock = 4_999L
        assertFalse(flights.tryAcquire("k"))
        clock = 5_000L
        assertTrue(flights.tryAcquire("k"))
    }

    @Test
    fun differentLinksDoNotBlockEachOther() {
        val flights = SingleFlight(now = { 0L })
        assertTrue(flights.tryAcquire("a"))
        assertTrue(flights.tryAcquire("b"))
    }

    @Test
    fun urlKeyIgnoresFragmentAndCaseOfSchemeAndHost() {
        assertEquals(downloadUrlKey("HTTPS://Host.Example/a/B.zip?x=1#frag"), downloadUrlKey("https://host.example/a/B.zip?x=1"))
        assertTrue(downloadUrlKey("https://host.example/a/B.zip") != downloadUrlKey("https://host.example/a/b.zip"))
    }

    private fun download(
        id: String,
        status: DownloadStatus,
        url: String = "https://x.example/f.mp4",
        key: String? = null,
        videoId: String = "v",
        bytes: Long = 0,
        total: Long? = null,
        updated: Long = 0,
        error: String? = null,
    ) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = "m", parentMetaType = "movie", videoId = videoId,
        title = "T", sourceStreamKey = key, streamTitle = "", providerName = "", providerAddonId = "A",
        sourceUrl = url, fileName = "f.mp4", status = status, downloadedBytes = bytes, totalBytes = total,
        errorMessage = error, createdAtEpochMs = 0, updatedAtEpochMs = updated,
    )

    @Test
    fun aRunningDownloadOfTheSameStreamOrLinkBlocksAnotherOne() {
        val items = listOf(
            download("1", DownloadStatus.Downloading, key = "url:https://x.example/f.mp4"),
            download("2", DownloadStatus.Completed, key = "k2", url = "https://done.example/a.zip"),
            download("3", DownloadStatus.Failed, key = "k3", url = "https://dead.example/a.zip"),
        )
        assertNotNull(activeStreamDownload(items, "v", "url:https://x.example/f.mp4"))
        assertNull(activeStreamDownload(items, "other-video", "url:https://x.example/f.mp4"))
        assertNull(activeStreamDownload(items, "v", "k2"), "a finished copy may be downloaded again")
        assertNull(activeStreamDownload(items, "v", "k3"), "a failed one may be retried")
        assertNotNull(activeUrlDownload(items, "HTTPS://X.example/f.mp4#x"))
        assertNull(activeUrlDownload(items, "https://done.example/a.zip"))
        assertNull(activeUrlDownload(items, "https://dead.example/a.zip"))
    }

    // ---- live progress -----------------------------------------------------------------------------------------------

    private val texts = LiveTexts("Queued", "Downloading", "Paused", "Done", "Failed", "%1\$s/s")

    @Test
    fun liveFiguresGivePercentAndSpeedAndEndInDoneOrFailed() {
        val running = liveOf(download("1", DownloadStatus.Downloading, bytes = 420, total = 1000), speed = 3L * 1024 * 1024)
        assertEquals(42, running.percent)
        assertEquals(LivePhase.Downloading, running.phase)
        val text = formatLive(running, texts)
        assertTrue(text.startsWith("Downloading 42% · ") && text.endsWith("/s"), text)
        assertEquals("Queued", formatLive(liveOf(download("2", DownloadStatus.Queued), null), texts))
        assertEquals("Done", formatLive(liveOf(download("3", DownloadStatus.Completed, bytes = 10, total = 10), null), texts))
        assertEquals("Failed", formatLive(liveOf(download("4", DownloadStatus.Failed, error = "no space"), null), texts))
        assertEquals("Downloading", formatLive(liveOf(download("5", DownloadStatus.Downloading), null), texts), "size and speed unknown")
    }

    @Test
    fun aRowFindsItsDownloadByResolvedLinkRunningFirst() {
        val items = listOf(
            download("old", DownloadStatus.Completed, updated = 10),
            download("new", DownloadStatus.Downloading, bytes = 1, total = 2, updated = 20),
        )
        val live = liveMap(items) { null }
        assertEquals("new", liveForUrl(items, live, "https://x.example/f.mp4")?.downloadId)
        assertNull(liveForUrl(items, live, "https://other.example/f.mp4"))
    }

    @Test
    fun badgeItemPrefersRunningThenFinishedThenFailed() {
        val picked = downloadBadgeItems(
            listOf(
                download("a-done", DownloadStatus.Completed, key = "a"),
                download("a-run", DownloadStatus.Downloading, key = "a"),
                download("b-fail", DownloadStatus.Failed, key = "b", updated = 1),
                download("b-fail2", DownloadStatus.Failed, key = "b", updated = 5),
                download("c-done", DownloadStatus.Completed, key = "c"),
                download("other", DownloadStatus.Downloading, key = "z", videoId = "x"),
            ),
            "v",
        )
        assertEquals("a-run", picked["a"]?.id)
        assertEquals("b-fail2", picked["b"]?.id)
        assertEquals("c-done", picked["c"]?.id)
        assertNull(picked["z"])
    }

    // ---- stream probe ------------------------------------------------------------------------------------------------

    private fun direct(url: String?, addon: String = "A", block: (StreamItem) -> StreamItem = { it }) =
        block(StreamItem(name = "S", url = url, addonName = addon, addonId = addon))

    private fun reply(status: Int, type: String? = null, body: ByteArray = ByteArray(0)) =
        MirrorReply(status, "https://x.example/f", if (type != null) mapOf("content-type" to type) else emptyMap(), body)

    private val mp4 = ByteArray(64).also { "ftyp".encodeToByteArray().copyInto(it, 4) }

    @Test
    fun classifyIsFilePageOrDeadWithTheStatus() {
        assertEquals(StreamLinkProbe(206, StreamLinkKind.File), classifyStreamProbe(reply(206, "video/mp4", mp4)))
        assertEquals(StreamLinkProbe(200, StreamLinkKind.Page), classifyStreamProbe(reply(200, "text/html", "<html>".encodeToByteArray())))
        assertEquals(StreamLinkProbe(403, StreamLinkKind.Dead), classifyStreamProbe(reply(403)))
        assertEquals(StreamLinkProbe(404, StreamLinkKind.Dead), classifyStreamProbe(reply(404)))
        assertEquals(StreamLinkProbe(500, StreamLinkKind.Dead), classifyStreamProbe(reply(500)))
        assertEquals(StreamLinkKind.Unknown, classifyStreamProbe(reply(416)).kind, "a range a server cannot serve is not dead")
        assertEquals(StreamLinkKind.Unknown, classifyStreamProbe(reply(200, "application/json", "{}".encodeToByteArray())).kind)
        assertEquals(StreamLinkProbe(null, StreamLinkKind.Unknown), classifyStreamProbe(null), "no answer is never a verdict")
    }

    @Test
    fun onlyPlainDirectLinksAreProbedNeverAddonResolveEndpoints() {
        assertTrue(isProbeableStreamLink(direct("https://cdn.example/files/movie.mkv")))
        assertFalse(isProbeableStreamLink(direct(null)))
        assertFalse(isProbeableStreamLink(direct("magnet:?xt=urn:btih:abc")))
        assertFalse(isProbeableStreamLink(direct("http://127.0.0.1:11470/stream")))
        assertFalse(isProbeableStreamLink(direct("https://torrentio.strem.fun/resolve/realdebrid/KEY/hash/null/0/file.mkv")))
        assertFalse(isProbeableStreamLink(direct("https://addon.example/playback/abc/123")))
        assertFalse(isProbeableStreamLink(direct("https://addon.example/redirect?u=1")))
        assertFalse(isProbeableStreamLink(direct("https://cdn.example/a.mkv") { it.copy(debridResolved = true) }))
        assertFalse(isProbeableStreamLink(direct("https://cdn.example/a.mkv") { it.copy(infoHash = "abc") }))
        assertFalse(isProbeableStreamLink(direct("https://cdn.example/a.mkv") { it.copy(clientResolve = StreamClientResolve(type = "debrid", infoHash = "abc")) }))
    }

    @Test
    fun tagsArePageAndTheErrorCodeAndNothingForAGoodOrUnknownLink() {
        assertEquals(listOf<StreamTag>(StreamTag.Page), streamTags(true, null))
        assertEquals(listOf<StreamTag>(StreamTag.Page), streamTags(false, StreamLinkProbe(200, StreamLinkKind.Page)))
        assertEquals(listOf<StreamTag>(StreamTag.Status(403)), streamTags(false, StreamLinkProbe(403, StreamLinkKind.Dead)))
        assertEquals(emptyList<StreamTag>(), streamTags(false, StreamLinkProbe(206, StreamLinkKind.File)))
        assertEquals(emptyList<StreamTag>(), streamTags(false, StreamLinkProbe(null, StreamLinkKind.Unknown)))
        assertTrue(direct(null) { it.copy(externalUrl = "https://page.example/watch") }.isPageByShape())
        assertFalse(direct("https://cdn.example/a.mkv").isPageByShape())
    }

    @Test
    fun theSchedulerRunsTwoAtATimeAndKeepsAnswers() = runBlocking {
        var active = 0
        var peak = 0
        var calls = 0
        val http = MirrorProbeHttp { _, _, _, range, maxBytes ->
            calls++
            active++
            peak = maxOf(peak, active)
            delay(30)
            active--
            assertEquals("bytes=0-${STREAM_PROBE_BYTES - 1}", range)
            assertEquals(STREAM_PROBE_BYTES, maxBytes)
            reply(403)
        }
        val scheduler = StreamProbeScheduler(now = { 0L }, http = { http })
        val streams = List(6) { direct("https://cdn.example/$it.mkv") }
        val results = streams.map { async { scheduler.probe(it) } }.awaitAll()
        assertTrue(results.all { it?.httpStatus == 403 })
        assertEquals(STREAM_PROBE_CONCURRENCY, peak)
        assertEquals(6, calls)
        scheduler.probe(streams[0])
        assertEquals(6, calls, "a second look at the same link is served from the cache")
    }

    @Test
    fun theSchedulerNeverAsksAnEndpointThatResolves() = runBlocking {
        var calls = 0
        val http = MirrorProbeHttp { _, _, _, _, _ -> calls++; reply(200) }
        val scheduler = StreamProbeScheduler(now = { 0L }, http = { http })
        assertNull(scheduler.probe(direct("https://addon.example/resolve/rd/KEY/hash/0/f.mkv")))
        assertEquals(0, calls)
    }

    @Test
    fun aCachedAnswerExpires() = runBlocking {
        var clock = 0L
        var calls = 0
        val http = MirrorProbeHttp { _, _, _, _, _ -> calls++; reply(404) }
        val scheduler = StreamProbeScheduler(now = { clock }, http = { http })
        val s = direct("https://cdn.example/x.mkv")
        scheduler.probe(s)
        clock = 11 * 60_000L
        scheduler.probe(s)
        assertEquals(2, calls)
    }

    // ---- FIX-450 ---------------------------------------------------------------------------------------------------

    @Test
    fun aTappedBlankLinkIsTurnedIntoASameWindowLinkButAScriptPopupStaysACandidate() {
        val script = ForkBrowserScripts.COSMETIC_SCRIPT
        assertTrue("addEventListener('click',tapped,true)" in script, "taps on target=_blank anchors are rewritten")
        assertTrue("ev.isTrusted" in script && "'_self'" in script, "only a real tap, to the same window")
        // A script window.open to another site still never becomes a page; an ad host stays dropped.
        assertEquals(PopupAction.Candidate, popup("https://hoster.example/page"))
        assertEquals(PopupAction.Drop, popup("https://adnet.example/click"))
    }

    @Test
    fun theCosmeticScriptNeverHidesChallengeFramesOrFormBoxes() {
        val script = ForkBrowserScripts.COSMETIC_SCRIPT
        for (host in listOf("hcaptcha\\.com", "recaptcha", "challenges\\.cloudflare\\.com", "turnstile")) {
            assertTrue(host in script, "allowlisted: $host")
        }
        assertTrue("if(c.safe||" in script, "a safe box returns before any hide rule")
        assertTrue("input:not([type=hidden])" in script, "a box with a form field is left alone")
        assertTrue("late&&!c.wanted&&(c.nl>0||c.close)" in script, "a late box needs links or a close control, not only a frame")
    }

    @Test
    fun aDownloadBadgeChangesOnlyTheRowOfItsStream() {
        val a = direct("https://cdn.example/a.mkv", "A")
        val b = direct("https://cdn.example/b.mkv", "B")
        val keyA = ForkStreamKeys.of(a)
        var items = listOf(download("da", DownloadStatus.Downloading, key = keyA, bytes = 100, total = 1000))
        val live = androidx.compose.runtime.mutableStateOf(liveMap(items) { null })
        val source = DownloadBadgeSource("v", live, texts, "Downloaded") { items }
        val rowA = androidx.compose.runtime.derivedStateOf { source.textFor(a) }
        val rowB = androidx.compose.runtime.derivedStateOf { source.textFor(b) }
        assertEquals("Downloading 10%", rowA.value)
        assertNull(rowB.value, "a stream without a download has no tag")
        items = items.map { it.copy(downloadedBytes = 500) }
        live.value = liveMap(items) { null }
        assertEquals("Downloading 50%", rowA.value, "one tick moves the text of that stream's row")
        assertNull(rowB.value)
    }

    @Test
    fun aFailedLiveTagIsShortAndItsReasonIsSeparate() {
        val failed = liveOf(download("4", DownloadStatus.Failed, error = "java.net.SocketTimeoutException: https://x.example/f"), null)
        assertEquals("Failed", formatLive(failed, texts))
        assertEquals("java.net.SocketTimeoutException: https://x.example/f", liveFailReason(failed))
        assertNull(liveFailReason(liveOf(download("5", DownloadStatus.Downloading), null)))
    }

    @Test
    fun aLayeredListKeepsItsCoreForTheFallback() {
        val list = AdBlockList.parseLayered("core.example\n", "extra.example\n")
        assertEquals(2, list.size)
        assertEquals(1, list.core?.size)
        assertTrue(list.shouldBlock("https://sub.extra.example/x", null))
        assertNull(AdBlockList.parseLayered("core.example\n", "").core, "nothing to fall back to when the core is the whole list")
    }
}

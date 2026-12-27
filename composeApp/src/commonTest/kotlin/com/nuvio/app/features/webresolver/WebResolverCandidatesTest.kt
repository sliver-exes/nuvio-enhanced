package com.nuvio.app.features.webresolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebResolverCandidatesTest {
    private val page = "https://host.example/files/page.html?id=7"

    @Test
    fun relativeReferencesResolveAgainstThePage() {
        assertEquals("https://host.example/files/a.mkv", resolvePageReference(page, "a.mkv"))
        assertEquals("https://host.example/files/sub/a.mkv", resolvePageReference(page, "./sub/a.mkv"))
        assertEquals("https://host.example/a.mkv", resolvePageReference(page, "../a.mkv"))
        assertEquals("https://host.example/a.mkv", resolvePageReference(page, "/a.mkv"))
        assertEquals("https://cdn.example/a.mkv", resolvePageReference(page, "//cdn.example/a.mkv"))
        assertEquals("http://other.example/a.mkv", resolvePageReference(page, "http://other.example/a.mkv#frag"))
        assertEquals("https://host.example/files/page.html?x=1", resolvePageReference(page, "?x=1"))
    }

    @Test
    fun nonHttpReferencesAreDropped() {
        assertNull(resolvePageReference(page, "javascript:void(0)"))
        assertNull(resolvePageReference(page, "data:video/mp4;base64,AAAA"))
        assertNull(resolvePageReference(page, "blob:https://host.example/uuid"))
        assertNull(resolvePageReference(page, "mailto:a@b.c"))
        assertNull(resolvePageReference(page, "#top"))
        assertNull(resolvePageReference(page, " "))
    }

    @Test
    fun markupAndScriptLinksAreCollected() {
        val html = """
            <a href="/dl/movie.mkv">Get</a>
            <video src='clip.mp4'></video>
            <div data-url="https://cdn.example/x.m3u8"></div>
            <script>var u = "https:\/\/cdn.example\/s.webm?a=1&b=2"; var v = 'https://cdn.example/t.avi';</script>
        """.trimIndent()
        val values = collectPageReferences(html).map { it.value }
        assertTrue("/dl/movie.mkv" in values)
        assertTrue("clip.mp4" in values)
        assertTrue("https://cdn.example/x.m3u8" in values)
        assertTrue("https://cdn.example/s.webm?a=1&b=2" in values)
        assertTrue("https://cdn.example/t.avi" in values)
    }

    @Test
    fun rankingPutsMediaElementsThenMediaFilesThenDownloadLinks() {
        val refs = listOf(
            CandidateRef("/get/download?id=1"),
            CandidateRef("/style.css"),
            CandidateRef("/movie.mkv"),
            CandidateRef("/about"),
            CandidateRef("/stream/abc", isMediaElement = true),
            CandidateRef("/movie.mkv"),
            CandidateRef(page),
        )
        assertEquals(
            listOf(
                "https://host.example/stream/abc",
                "https://host.example/movie.mkv",
                "https://host.example/get/download?id=1",
            ),
            rankCandidateUrls(refs, page),
        )
    }

    @Test
    fun rankingKeepsPageOrderWithinARankAndStopsAtFive() {
        val refs = (1..9).map { CandidateRef("/f$it.mp4") }
        assertEquals((1..5).map { "https://host.example/f$it.mp4" }, rankCandidateUrls(refs, page))
    }

    @Test
    fun assetsNeverCountAsDownloadLinks() {
        val refs = listOf(CandidateRef("/static/download.js"), CandidateRef("/img/download.png"))
        assertTrue(rankCandidateUrls(refs, page).isEmpty())
    }

    @Test
    fun extractCandidateUrlsRunsTheWholeChain() {
        val html = """<a href="/x/ep1.mkv">one</a><img src="/logo.png"><a href="/about">about</a>"""
        assertEquals(listOf("https://host.example/x/ep1.mkv"), extractCandidateUrls(html, page))
    }

    @Test
    fun domScanResultIsParsed() {
        val refs = parseDomScan("V\thttps://a.example/v\nA\thttps://a.example/l\n\nA\t")
        assertEquals(
            listOf(CandidateRef("https://a.example/v", true), CandidateRef("https://a.example/l", false)),
            refs,
        )
        assertTrue(parseDomScan(null).isEmpty())
    }

    @Test
    fun mediaRepliesAreFilesAndPagesAreNot() {
        assertTrue(isMediaReply("video/mp4", null, null))
        assertTrue(isMediaReply("application/octet-stream", null, byteArrayOf(0, 1, 2)))
        assertTrue(isMediaReply("text/plain", "attachment; filename=a.mkv", null))
        assertTrue(isMediaReply("application/vnd.apple.mpegurl", null, null))
        assertFalse(isMediaReply("text/html; charset=utf-8", null, null))
        assertFalse(isMediaReply("application/octet-stream", null, "<!DOCTYPE html><html>".encodeToByteArray()))
        assertFalse(isMediaReply("application/json", null, "{}".encodeToByteArray()))
        assertFalse(isMediaReply(null, null, null))
    }

    @Test
    fun domScanReadsVideoLinkAndRequestedLines() {
        val scan = "T\tx\nV\thttps://a.example/v.m3u8\nA\thttps://a.example/x.mkv\nR\txmlhttprequest\thttps://c.example/i.m3u8"
        assertEquals(listOf("https://a.example/v.m3u8", "https://a.example/x.mkv", "https://c.example/i.m3u8"), parseDomScan(scan).map { it.value })
    }

    private fun frame(vendor: String, w: Int, h: Int, visible: Int = 1, badge: Int = 0) = "F\t$vendor\t$w\t$h\t$visible\t$badge"

    @Test
    fun visibleCaptchaWidgetsBlock() {
        assertTrue(isBlockingChallenge(frame("recaptcha", 304, 78)))
        assertTrue(isBlockingChallenge(frame("hcaptcha", 303, 78)))
        assertTrue(isBlockingChallenge("T\tx\n" + frame("turnstile", 300, 65)))
        assertTrue(isBlockingChallenge("T\tJust a moment...\nX\t1"))
    }

    @Test
    fun invisibleOrSelfPassingChecksDoNotBlock() {
        // reCAPTCHA v3 corner badge, a hidden frame, a tiny frame, Cloudflare's self-passing page
        assertFalse(isBlockingChallenge(frame("recaptcha", 256, 60, badge = 1)))
        assertFalse(isBlockingChallenge(frame("recaptcha", 304, 78, visible = 0)))
        assertFalse(isBlockingChallenge(frame("recaptcha", 0, 0)))
        assertFalse(isBlockingChallenge("T\tJust a moment...\nA\thttps://a.example/x"))
        assertFalse(isBlockingChallenge("V\thttps://a.example/v.mp4"))
        assertFalse(isBlockingChallenge(null))
    }

    private val watchPage = "https://host.example/watch"

    @Test
    fun linksAreNeverTaken() {
        assertNull(pageLoadedFileUrl("A\thttps://cdn.example/a.mkv", watchPage, waitedMs = 10_000))
    }

    @Test
    fun longVideoElementIsTakenShortOneIsAnAd() {
        assertEquals("https://cdn.example/film.mp4", pageLoadedFileUrl("V\t5400.5\thttps://cdn.example/film.mp4", watchPage))
        assertNull(pageLoadedFileUrl("V\t15.0\thttps://cdn.example/preroll.mp4", watchPage, waitedMs = 10_000))
        assertEquals(
            "https://cdn.example/film.mp4",
            pageLoadedFileUrl("V\t15\thttps://cdn.example/preroll.mp4\nV\t3000\thttps://cdn.example/film.mp4", watchPage),
        )
    }

    @Test
    fun streamingManifestsAreTakenAtOnce() {
        assertEquals("https://cdn.example/h/i.m3u8?t=1", pageLoadedFileUrl("R\tfetch\t900\thttps://cdn.example/h/i.m3u8?t=1", watchPage))
        assertEquals("https://cdn.example/d.mpd", pageLoadedFileUrl("V\t-1\thttps://cdn.example/d.mpd", watchPage))
    }

    @Test
    fun unknownDurationWaitsThenTakesTheLargestOnly() {
        val scan = "V\t-1\thttps://cdn.example/a.mp4\nR\tmedia\t2000000\thttps://cdn.example/a.mp4\nR\tmedia\t900000000\thttps://cdn.example/b.mkv"
        assertNull(pageLoadedFileUrl(scan, watchPage, waitedMs = 1_000))
        assertEquals("https://cdn.example/b.mkv", pageLoadedFileUrl(scan, watchPage, waitedMs = 3_000))
        assertNull(pageLoadedFileUrl("R\tmedia\t5\thttps://cdn.example/a.mp4\nR\tmedia\t5\thttps://cdn.example/b.mp4", watchPage, waitedMs = 9_000))
        assertNull(pageLoadedFileUrl("R\tscript\t900\thttps://cdn.example/a.mp4", watchPage, waitedMs = 9_000))
    }

    @Test
    fun adHostsAndBlobsAreSkipped() {
        assertNull(pageLoadedFileUrl("V\t600\thttps://pubads.g.doubleclick.net/v.mp4", watchPage, waitedMs = 9_000))
        assertNull(pageLoadedFileUrl("R\tmedia\t999\thttps://imasdk.googleapis.com/a.m3u8", watchPage, waitedMs = 9_000))
        assertNull(pageLoadedFileUrl("V\t600\tblob:https://host.example/uuid", watchPage, waitedMs = 9_000))
        // the blob's real source is the page's own request
        assertEquals(
            "https://cdn.example/i.m3u8",
            pageLoadedFileUrl("V\t600\tblob:https://host.example/uuid\nR\tfetch\t10\thttps://cdn.example/i.m3u8", watchPage),
        )
        assertTrue(isAdHost("https://securepubads.g.doubleclick.net/x"))
        assertFalse(isAdHost("https://cdn.example/x"))
    }

    @Test
    fun archivesOnlyForDownloads() {
        val scan = "R\tfetch\t100\thttps://cdn.example/pack.zip"
        assertNull(pageLoadedFileUrl(scan, watchPage, waitedMs = 9_000))
        assertEquals("https://cdn.example/pack.zip", pageLoadedFileUrl(scan, watchPage, acceptArchives = true))
    }

    @Test
    fun pageRequestedPlaylistsRankAsMedia() {
        val refs = parseDomScan("A\thttps://a.example/app.js\nA\thttps://cdn.example/hls/index.m3u8?t=1")
        assertEquals(listOf("https://cdn.example/hls/index.m3u8?t=1"), rankCandidateUrls(refs, "https://a.example/watch"))
    }

    @Test
    fun archiveLinksRankOnlyForTheDownloader() {
        val refs = listOf(CandidateRef("https://cdn.example/pack.zip"))
        assertTrue(rankCandidateUrls(refs, "https://a.example/p").isEmpty())
        assertEquals(listOf("https://cdn.example/pack.zip"), rankCandidateUrls(refs, "https://a.example/p", acceptArchives = true))
    }
}

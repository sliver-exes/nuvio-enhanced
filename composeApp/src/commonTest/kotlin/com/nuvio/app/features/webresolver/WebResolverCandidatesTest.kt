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
    fun domScanReadsOnlyVideoAndLinkLinesAndSpotsChallenges() {
        val scan = "T\tJust a moment...\nC\t1\nV\thttps://a.example/v.m3u8\nA\thttps://a.example/x.mkv"
        assertEquals(2, parseDomScan(scan).size)
        assertTrue(parseDomChallenge(scan))
        assertFalse(parseDomChallenge("V\thttps://a.example/v.mp4"))
        assertFalse(parseDomChallenge(null))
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

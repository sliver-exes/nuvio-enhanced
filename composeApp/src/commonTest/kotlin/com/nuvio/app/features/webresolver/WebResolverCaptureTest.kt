package com.nuvio.app.features.webresolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebResolverCaptureTest {

    private fun response(
        url: String = "https://cdn.example/dl",
        mime: String? = null,
        disposition: String? = null,
        canRender: Boolean = true,
        mainFrame: Boolean = true,
        download: Boolean = false,
    ) = WebNavigationResponse(url, mime, disposition, canRender, mainFrame, download)

    @Test
    fun onlyWebPagesStayInTheBrowser() {
        assertTrue(isAllowedWebUrl("https://host.example/page"))
        assertTrue(isAllowedWebUrl("HTTP://host.example/page"))
        assertFalse(isAllowedWebUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(isAllowedWebUrl("market://details?id=com.app"))
        assertFalse(isAllowedWebUrl("file:///sdcard/x.mp4"))
        assertFalse(isAllowedWebUrl("javascript:alert(1)"))
        assertFalse(isAllowedWebUrl("https://"))
        assertFalse(isAllowedWebUrl(""))
    }

    @Test
    fun videoAndAudioTypesAreCaptured() {
        assertTrue(shouldCaptureResponse(response(mime = "video/mp4")))
        assertTrue(shouldCaptureResponse(response(mime = "video/x-matroska; charset=binary")))
        assertTrue(shouldCaptureResponse(response(mime = "audio/mpeg")))
        assertTrue(shouldCaptureResponse(response(mime = "application/vnd.apple.mpegurl")))
        assertTrue(shouldCaptureResponse(response(mime = "application/x-matroska")))
    }

    @Test
    fun webPagesAreNeverCaptured() {
        assertFalse(shouldCaptureResponse(response(mime = "text/html")))
        assertFalse(shouldCaptureResponse(response(mime = "text/html; charset=utf-8", canRender = false)))
        assertFalse(shouldCaptureResponse(response(mime = "application/xhtml+xml")))
    }

    @Test
    fun attachmentsAreCaptured() {
        assertTrue(shouldCaptureResponse(response(mime = "application/octet-stream", disposition = "attachment; filename=\"movie.mkv\"")))
        assertTrue(shouldCaptureResponse(response(mime = "application/zip", disposition = "attachment")))
    }

    @Test
    fun subFramesAreCapturedOnlyWhenTheyAreDownloads() {
        assertFalse(shouldCaptureResponse(response(mime = "video/mp4", mainFrame = false)))
        assertFalse(shouldCaptureResponse(response(url = "https://ads.example/a.mp4", mime = "application/octet-stream", mainFrame = false)))
        assertFalse(shouldCaptureResponse(response(mime = "application/x-unknown", canRender = false, mainFrame = false)))
        assertFalse(shouldCaptureResponse(response(mime = "application/octet-stream", disposition = "inline; filename=a.mkv", mainFrame = false)))
        assertTrue(shouldCaptureResponse(response(mime = "video/mp4", disposition = "attachment; filename=a.mp4", mainFrame = false)))
        assertTrue(shouldCaptureResponse(response(mime = "application/zip", disposition = "attachment", mainFrame = false)))
        assertTrue(shouldCaptureResponse(response(mime = "video/mp4", mainFrame = false, download = true)))
        assertFalse(shouldCaptureResponse(response(mime = "text/html", disposition = "attachment", mainFrame = false)))
    }

    @Test
    fun genericBinaryNeedsAMediaNameOrAnUnrenderableType() {
        assertTrue(shouldCaptureResponse(response(url = "https://cdn.example/files/movie.mkv?token=1", mime = "application/octet-stream")))
        assertTrue(shouldCaptureResponse(response(mime = "application/octet-stream", disposition = "inline; filename=film.mp4")))
        assertFalse(shouldCaptureResponse(response(mime = "application/octet-stream")))
        assertTrue(shouldCaptureResponse(response(mime = "application/octet-stream", canRender = false)))
        assertTrue(shouldCaptureResponse(response(url = "https://cdn.example/a.mp4", mime = null)))
    }

    @Test
    fun renderableOrdinaryTypesStayInTheBrowser() {
        assertFalse(shouldCaptureResponse(response(mime = "image/png")))
        assertFalse(shouldCaptureResponse(response(mime = "application/json")))
        assertFalse(shouldCaptureResponse(response(mime = "text/plain")))
        assertTrue(shouldCaptureResponse(response(mime = "application/x-unknown", canRender = false)))
    }

    @Test
    fun fileNamesComeFromContentDisposition() {
        assertEquals("a b.mkv", contentDispositionFileName("attachment; filename=\"a b.mkv\""))
        assertEquals("movie.mp4", contentDispositionFileName("attachment; filename=movie.mp4; size=3"))
        assertEquals("Film%20One.mkv", contentDispositionFileName("attachment; filename*=UTF-8''Film%20One.mkv"))
        assertNull(contentDispositionFileName("inline"))
        assertNull(contentDispositionFileName(null))
    }

    @Test
    fun mediaFileNamesIgnoreQueryAndCase() {
        assertTrue(hasMediaFileName("https://cdn.example/Movie.MKV?x=1.html"))
        assertTrue(hasMediaFileName("clip.m3u8"))
        assertFalse(hasMediaFileName("https://host.example/download.php?file=movie.mkv"))
        assertFalse(hasMediaFileName("https://host.example/page.html"))
        assertFalse(hasMediaFileName(null))
    }

    @Test
    fun cookiesApplyToTheirDomainAndSubdomains() {
        val cookies = listOf(
            Triple(".host.example", "sid", "1"),
            Triple("cdn.host.example", "tok", "2"),
            Triple("other.example", "x", "3"),
        )
        assertEquals("sid=1; tok=2", cookieHeaderFor("cdn.host.example", cookies))
        assertEquals("sid=1", cookieHeaderFor("www.host.example", cookies))
        assertNull(cookieHeaderFor("evilhost.example", cookies))
        assertNull(cookieHeaderFor("host.example", emptyList()))
    }

    @Test
    fun captureHeadersKeepPageHeadersAndFillTheRest() {
        val headers = captureHeaders(
            pageHeaders = mapOf("referer" to "https://addon.example/", "X-Token" to "t"),
            userAgent = "UA/1",
            referer = "https://page.example/dl",
            cookie = "sid=1",
        )
        assertEquals("https://addon.example/", headers["referer"])
        assertNull(headers["Referer"])
        assertEquals("t", headers["X-Token"])
        assertEquals("UA/1", headers["User-Agent"])
        assertEquals("sid=1", headers["Cookie"])
    }

    @Test
    fun captureHeadersSkipEmptyValues() {
        val headers = captureHeaders(emptyMap(), userAgent = null, referer = "", cookie = null)
        assertTrue(headers.isEmpty())
    }
}

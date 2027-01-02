package com.nuvio.app.features.downloads

import com.nuvio.app.features.browser.MirrorProbeHttp
import com.nuvio.app.features.browser.MirrorReply
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs

/** Issue 450 item 25: the Add link probe reads the name and size from one request. */
class ForkAddLinkTest {
    private class Fake(val reply: MirrorReply?) : MirrorProbeHttp {
        var calls = 0
        var lastRange: String? = null
        override suspend fun request(method: String, url: String, headers: Map<String, String>, range: String?, maxBytes: Int): MirrorReply? {
            calls++
            lastRange = range
            return reply
        }
    }

    private fun reply(status: Int, url: String, headers: Map<String, String>, body: ByteArray = ByteArray(0)) =
        MirrorReply(status, url, headers.mapKeys { it.key.lowercase() }, body)

    @Test
    fun aFileGivesItsNameFromContentDispositionAndItsTotalSize() = runTest {
        val http = Fake(
            reply(
                206, "https://cdn.example/get?id=7",
                mapOf(
                    "Content-Disposition" to "attachment; filename=\"Kill.Boksoon.2023.2160p.mkv\"",
                    "Content-Range" to "bytes 0-65535/4294967296",
                    "Content-Type" to "video/x-matroska",
                ),
            ),
        )
        val probe = assertIs<AddLinkProbe.File>(ForkAddLink.probe("https://host.example/get?id=7", http))
        assertEquals("Kill.Boksoon.2023.2160p.mkv", probe.fileName)
        assertEquals(4_294_967_296L, probe.sizeBytes)
        assertTrue(probe.supportsRange)
        assertEquals("https://host.example/get?id=7", probe.url, "the downloader gets the link as pasted")
        assertEquals(1, http.calls, "one probe")
        assertEquals("bytes=0-65535", http.lastRange)
    }

    @Test
    fun withoutADispositionTheNameIsTheDecodedUrlSegmentAndSizeComesFromContentLength() = runTest {
        val http = Fake(reply(200, "https://h.example/dir/My%20Film%20%282020%29.mp4", mapOf("Content-Length" to "1234", "Content-Type" to "video/mp4")))
        val probe = assertIs<AddLinkProbe.File>(ForkAddLink.probe("https://h.example/dir/My%20Film%20%282020%29.mp4", http))
        assertEquals("My Film (2020).mp4", probe.fileName)
        assertEquals(1234L, probe.sizeBytes)
        assertEquals(false, probe.supportsRange)
    }

    @Test
    fun anyNonHtmlFileIsAcceptedWhateverItsType() = runTest {
        val http = Fake(reply(200, "https://h.example/a/book.pdf", mapOf("Content-Type" to "application/pdf", "Content-Length" to "99"), "%PDF-1.7".encodeToByteArray()))
        assertIs<AddLinkProbe.File>(ForkAddLink.probe("https://h.example/a/book.pdf", http))
    }

    @Test
    fun aWebPageIsReportedAsAPage() = runTest {
        val http = Fake(reply(200, "https://host.example/view/123", mapOf("Content-Type" to "text/html; charset=utf-8"), "<!doctype html><html><body>wait</body></html>".encodeToByteArray()))
        assertIs<AddLinkProbe.Page>(ForkAddLink.probe("https://host.example/view/123", http))
    }

    @Test
    fun errorsAndSilenceAreFailures() = runTest {
        val notFound = assertIs<AddLinkProbe.Failed>(ForkAddLink.probe("https://h.example/x.mkv", Fake(reply(404, "https://h.example/x.mkv", emptyMap()))))
        assertEquals("HTTP 404", notFound.reason)
        val silent = assertIs<AddLinkProbe.Failed>(ForkAddLink.probe("https://h.example/x.mkv", Fake(null)))
        assertEquals("no answer", silent.reason)
        assertIs<AddLinkProbe.Failed>(ForkAddLink.probe("ftp://h.example/x.mkv", Fake(null)))
        assertIs<AddLinkProbe.Failed>(ForkAddLink.probe("not a link", Fake(null)))
    }

    @Test
    fun aLinkIsFoundInPastedOrSharedText() {
        assertEquals("https://h.example/a.mkv", ForkAddLink.urlIn("https://h.example/a.mkv"))
        assertEquals("https://h.example/a.mkv?x=1", ForkAddLink.urlIn("Look at this: https://h.example/a.mkv?x=1, cool"))
        assertEquals("https://h.example/a.mkv", ForkAddLink.urlIn("(https://h.example/a.mkv)"))
        assertNull(ForkAddLink.urlIn("just some words"))
        assertNull(ForkAddLink.urlIn(null))
        assertNull(ForkAddLink.urlIn("ftp://h.example/a.mkv"))
    }
}

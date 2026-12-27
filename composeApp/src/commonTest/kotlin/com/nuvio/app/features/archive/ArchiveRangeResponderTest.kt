package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.downloads.GrowingConnection
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class FakeConnection(private val request: String) : GrowingConnection {
    val written = ByteSink()
    override fun readHead(): String? = request
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        written.bytes(buffer.copyOfRange(offset, offset + length))
    }
    override fun close() = Unit

    /** Status line, headers (lowercased names) and body of what was written. */
    fun response(): Triple<String, Map<String, String>, ByteArray> {
        val all = written.toByteArray()
        var split = 0
        while (split + 3 < all.size && !(all[split] == '\r'.code.toByte() && all[split + 1] == '\n'.code.toByte() &&
                all[split + 2] == '\r'.code.toByte() && all[split + 3] == '\n'.code.toByte())) split++
        val head = all.copyOfRange(0, split).decodeToString().split("\r\n")
        val headers = head.drop(1).associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
        return Triple(head.first(), headers, all.copyOfRange(split + 4, all.size))
    }
}

class ArchiveRangeResponderTest {
    private val payload = patternBytes(100_000, 21)
    private val blockLength = 8192
    private val zip = buildZip(listOf(blockEntry("Movie.mkv", payload, blockLength)))
    private val mapping: ZipEntryMapping = run {
        val source = MemoryArchiveSource(zip)
        peekZip(source).video!!.mapping
    }

    private fun responder() = ArchiveRangeResponder(
        mapping = mapping,
        path = "/nuvio-growing/t/Movie.mkv",
        fileName = "Movie.mkv",
        openSource = { MemoryArchiveSource(zip) },
    )

    private fun get(range: String?, method: String = "GET", path: String = "/nuvio-growing/t/Movie.mkv"): FakeConnection {
        val request = "$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\n" + (range?.let { "Range: $it\r\n" } ?: "") + "\r\n"
        return FakeConnection(request).also { responder().respond(it) }
    }

    @Test
    fun wholeFile() {
        val (status, headers, body) = get(null).response()
        assertEquals("HTTP/1.1 200 OK", status)
        assertEquals("100000", headers["content-length"])
        assertEquals("video/x-matroska", headers["content-type"])
        assertEquals("bytes", headers["accept-ranges"])
        assertContentEquals(payload, body)
    }

    @Test
    fun rangeAcrossBlockBoundaries() {
        val (status, headers, body) = get("bytes=8000-30000").response()
        assertEquals("HTTP/1.1 206 Partial Content", status)
        assertEquals("bytes 8000-30000/100000", headers["content-range"])
        assertContentEquals(payload.copyOfRange(8000, 30001), body)
    }

    @Test
    fun openEndedAndSuffixRanges() {
        assertContentEquals(payload.copyOfRange(99_000, 100_000), get("bytes=99000-").response().third)
        val suffix = get("bytes=-500").response()
        assertEquals("bytes 99500-99999/100000", suffix.second["content-range"])
        assertContentEquals(payload.copyOfRange(99_500, 100_000), suffix.third)
    }

    @Test
    fun singleByteAtABlockEdge() {
        assertContentEquals(byteArrayOf(payload[8192]), get("bytes=8192-8192").response().third)
        assertContentEquals(byteArrayOf(payload[8191]), get("bytes=8191-8191").response().third)
    }

    @Test
    fun headAnswersWithoutBody() {
        val (status, headers, body) = get(null, method = "HEAD").response()
        assertEquals("HTTP/1.1 200 OK", status)
        assertEquals("100000", headers["content-length"])
        assertEquals(0, body.size)
    }

    @Test
    fun unsatisfiableAndUnknownPath() {
        val (status, headers, _) = get("bytes=200000-").response()
        assertEquals("HTTP/1.1 416 Range Not Satisfiable", status)
        assertEquals("bytes */100000", headers["content-range"])
        assertEquals("HTTP/1.1 404 Not Found", get(null, path = "/other").response().first)
        assertEquals("HTTP/1.1 405 Method Not Allowed", get(null, method = "POST").response().first)
    }

    @Test
    fun nextSpanNeverCrossesABlockHeader() {
        val m = ZipEntryMapping.StoredBlocks(100, 1000, 3500, 3520)
        assertEquals(ArchiveSpan(100L + 5, 1000), nextArchiveSpan(m, 0, 3499, 64 * 1024))
        assertEquals(ArchiveSpan(100L + 5 + 990, 10), nextArchiveSpan(m, 990, 3499, 64 * 1024))
        assertEquals(ArchiveSpan(100L + 1005 + 5, 100), nextArchiveSpan(m, 1000, 1099, 64 * 1024))
        assertEquals(ArchiveSpan(100L + 3 * 1005 + 5, 500), nextArchiveSpan(m, 3000, 3499, 64 * 1024))
        assertEquals(ArchiveSpan(100L + 5, 256), nextArchiveSpan(m, 0, 3499, 256))
    }

    @Test
    fun plainEntryServedInOneSpan() {
        val m = ZipEntryMapping.Plain(50, 400_000)
        assertEquals(ArchiveSpan(50L + 10, 65_536), nextArchiveSpan(m, 10, 399_999, 65_536))
        assertEquals(ArchiveSpan(50L + 399_990, 10), nextArchiveSpan(m, 399_990, 399_999, 65_536))
    }

    @Test
    fun mimeTypes() {
        assertEquals("video/x-matroska", videoMimeType("a.MKV"))
        assertEquals("video/mp4", videoMimeType("a.m4v"))
        assertTrue(videoMimeType("a.bin").startsWith("application/"))
    }
}

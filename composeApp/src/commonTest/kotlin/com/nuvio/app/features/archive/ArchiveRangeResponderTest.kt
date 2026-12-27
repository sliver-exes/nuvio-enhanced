package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZIP_METHOD_STORED
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.downloads.GrowingConnection
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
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

    private val file = mapping.toVirtualFile(SegmentSource.LocalFile("zip"), "Movie.mkv")!!

    private fun responder() = ArchiveRangeResponder(
        file = file,
        path = "/nuvio-growing/t/Movie.mkv",
        openSource = { VirtualFileSource(file) { MemoryArchiveSource(zip) } },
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
    fun zipMappingBecomesOneBlockLayoutSegment() {
        val file = mapping.toVirtualFile(SegmentSource.Remote("https://example.invalid/a.zip"), "Movie.mkv")!!
        assertEquals(1, file.segments.size)
        assertEquals(100_000L, file.size)
        assertEquals(BlockLayout(8192, 5), file.segments.single().layout)
        assertEquals(null, ZipEntryMapping.Compressed(0, 10, 20).toVirtualFile(SegmentSource.LocalFile("x"), "a.mkv"))
    }

    @Test
    fun segmentsInDifferentSourcesReadAsOneFile() {
        val a = patternBytes(3000, 1)
        val b = patternBytes(2000, 2)
        val c = patternBytes(500, 3)
        // b sits inside a bigger buffer at offset 700; c is the growing (finished) third part.
        val bBig = ByteArray(700) + b + ByteArray(100)
        val growing = object : GrowingFile {
            override val written = c.size.toLong()
            override val done = true
            override val expectedLength = c.size.toLong()
            override fun readAtWaiting(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
                if (offset >= c.size) return -1
                val n = minOf(count, (c.size - offset).toInt())
                c.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + n)
                return n
            }
        }
        val file = VirtualFile(
            "m.mkv", "video/x-matroska",
            listOf(
                VirtualSegment(SegmentSource.LocalFile("a"), 0, 3000),
                VirtualSegment(SegmentSource.Remote("https://h/b"), 700, 2000),
                VirtualSegment(SegmentSource.Growing(growing), 0, 500),
            ),
        )
        val opener = SegmentOpener { src ->
            when (src) {
                is SegmentSource.LocalFile -> MemoryArchiveSource(a)
                is SegmentSource.Remote -> MemoryArchiveSource(bBig)
                is SegmentSource.Growing -> GrowingFileSource(src.file)
                else -> null
            }
        }
        val expected = a + b + c
        assertEquals(5500L, file.size)
        val reader = VirtualFileSource(file, opener)
        val out = ByteArray(5500)
        var at = 0
        while (at < out.size) {
            val n = reader.readAt(at.toLong(), out, at, minOf(1000, out.size - at))
            assertTrue(n > 0)
            at += n
        }
        assertContentEquals(expected, out)
        // A read at a segment edge stops at the edge.
        val edge = ByteArray(100)
        assertEquals(10, reader.readAt(2990, edge, 0, 100))
        assertEquals(-1, reader.readAt(5500, edge, 0, 10))
        assertEquals(2, file.segmentIndexAt(5000))
    }

    @Test
    fun transformRunsOnTheBytesRead() {
        val data = patternBytes(100, 4)
        val file = VirtualFile(
            "m.mkv", "video/x-matroska",
            listOf(
                VirtualSegment(SegmentSource.LocalFile("a"), 10, 50, transform = object : SegmentTransform {
                    override fun apply(segmentPosition: Long, buffer: ByteArray, offset: Int, count: Int) {
                        for (i in 0 until count) buffer[offset + i] = (buffer[offset + i].toInt() xor 0xFF).toByte()
                    }
                }),
            ),
        )
        val reader = VirtualFileSource(file) { MemoryArchiveSource(data) }
        val out = ByteArray(50)
        assertEquals(50, reader.readAt(0, out, 0, 50))
        assertContentEquals(ByteArray(50) { (data[10 + it].toInt() xor 0xFF).toByte() }, out)
    }

    @Test
    fun zipMapperAsksForThePasswordOfAnEncryptedVideo() {
        val payload = patternBytes(3000, 9)
        val locked = buildZip(listOf(FixtureEntry("a.mkv", ZIP_METHOD_STORED, payload, payload, encrypted = true)))
        val refused = assertIs<StreamMapResult.Refused>(
            StreamMappers.map(StreamProbe(MemoryArchiveSource(locked), SegmentSource.LocalFile("a.zip"), "a.zip")),
        )
        assertEquals(NotStreamable.Encrypted(needsPassword = true), refused.reason)
        // Two videos, one locked: still no single video, not a password question.
        val two = buildZip(listOf(storedEntry("b.mkv", payload), FixtureEntry("a.mkv", ZIP_METHOD_STORED, payload, payload, encrypted = true)))
        val none = assertIs<StreamMapResult.Refused>(
            StreamMappers.map(StreamProbe(MemoryArchiveSource(two), SegmentSource.LocalFile("a.zip"), "a.zip")),
        )
        assertIs<NotStreamable.Corrupt>(none.reason)
    }

    @Test
    fun zipMapperRefusesCompressedAndMapsStored() {
        val stored = buildZip(listOf(storedEntry("a.mkv", patternBytes(5000, 5))))
        val probe = StreamProbe(MemoryArchiveSource(stored), SegmentSource.LocalFile("a.zip"), "a.zip")
        val mapped = assertIs<StreamMapResult.Mapped>(StreamMappers.map(probe))
        assertEquals(5000L, mapped.file.size)
        val deflated = buildZip(listOf(deflatedEntry("a.mkv")))
        val refused = assertIs<StreamMapResult.Refused>(
            StreamMappers.map(StreamProbe(MemoryArchiveSource(deflated), SegmentSource.LocalFile("a.zip"), "a.zip")),
        )
        assertEquals(NotStreamable.Compressed, refused.reason)
    }

    @Test
    fun mimeTypes() {
        assertEquals("video/x-matroska", videoMimeType("a.MKV"))
        assertEquals("video/mp4", videoMimeType("a.m4v"))
        assertTrue(videoMimeType("a.bin").startsWith("application/"))
    }
}

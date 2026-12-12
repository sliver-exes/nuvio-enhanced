package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GrowingFileServerTest {
    private val total = 1000L

    @Test
    fun rangeParsing() {
        assertEquals(HttpRange.Whole, parseHttpRange(null, total))
        assertEquals(HttpRange.Whole, parseHttpRange("items=0-1", total))
        assertEquals(HttpRange.Part(0, 99), parseHttpRange("bytes=0-99", total))
        assertEquals(HttpRange.Part(500, 999), parseHttpRange("bytes=500-", total))
        assertEquals(HttpRange.Part(900, 999), parseHttpRange("bytes=-100", total))
        assertEquals(HttpRange.Part(0, 999), parseHttpRange("bytes=-5000", total))
        // The end is clamped to the last byte.
        assertEquals(HttpRange.Part(10, 999), parseHttpRange("bytes=10-5000", total))
        assertEquals(HttpRange.Unsatisfiable, parseHttpRange("bytes=1000-", total))
        assertEquals(HttpRange.Unsatisfiable, parseHttpRange("bytes=-0", total))
        // Malformed and multi-range headers are ignored.
        assertEquals(HttpRange.Whole, parseHttpRange("bytes=9-3", total))
        assertEquals(HttpRange.Whole, parseHttpRange("bytes=a-b", total))
        assertEquals(HttpRange.Whole, parseHttpRange("bytes=0-1,5-9", total))
    }

    @Test
    fun requestHeadParsing() {
        val head = assertNotNullHead("GET /t/x.mkv?a=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nRange: bytes=5-\r\n\r\n")
        assertEquals("GET", head.method)
        assertEquals("/t/x.mkv", head.path)
        assertEquals("bytes=5-", head.header("RANGE"))
        assertEquals(null, parseHttpRequestHead("garbage"))
    }

    private fun assertNotNullHead(text: String) = parseHttpRequestHead(text) ?: error("not parsed")

    /** A file whose bytes are position % 251, with a movable safe prefix and run flag. */
    private class Fake(var safe: Long, var running: Boolean = true) {
        val reads = mutableListOf<Pair<Long, Int>>()
        val reader = object : GrowingFileReader {
            override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
                reads += offset to length
                for (i in 0 until length) buffer[bufferOffset + i] = ((offset + i) % 251).toByte()
                return length
            }

            override fun close() {}
        }
    }

    private class FakeConnection(val head: String) : GrowingConnection {
        val out = ArrayList<Byte>()
        override fun readHead() = head
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            for (i in 0 until length) out += buffer[offset + i]
        }

        override fun close() {}
        fun text() = out.toByteArray().decodeToString()
    }

    private fun file(fake: Fake) = GrowingLocalFile(
        partPath = "/d/t.mkv.part", finalPath = "/d/t.mkv", totalBytes = total,
        safeBytes = { fake.safe }, openReader = { fake.reader }, isRunning = { fake.running },
    )

    private fun bodyOf(connection: FakeConnection): ByteArray {
        val bytes = connection.out.toByteArray()
        val split = bytes.decodeToString().indexOf("\r\n\r\n") + 4
        return bytes.copyOfRange(split, bytes.size)
    }

    @Test
    fun servesARangeInsideTheSafePrefixWithTheTotalSize() {
        val fake = Fake(safe = 600)
        val connection = FakeConnection("GET /p HTTP/1.1\r\nRange: bytes=100-199\r\n\r\n")
        GrowingFileResponder(file(fake), "/p", pause = { true }).respond(connection)
        val text = connection.text()
        assertTrue(text.startsWith("HTTP/1.1 206 Partial Content"))
        assertTrue("Content-Range: bytes 100-199/1000" in text)
        assertTrue("Content-Length: 100" in text)
        assertEquals(List(100) { ((100 + it) % 251).toByte() }, bodyOf(connection).toList())
    }

    @Test
    fun bytesAlreadyOnDiskAreServedWithoutAnyWait() {
        val fake = Fake(safe = 1000)
        var pauses = 0
        val connection = FakeConnection("GET /p HTTP/1.1\r\nRange: bytes=200-399\r\n\r\n")
        GrowingFileResponder(file(fake), "/p", pause = { pauses++; true }).respond(connection)
        assertEquals(0, pauses)
        assertEquals(200, bodyOf(connection).size)
    }

    @Test
    fun onlyABackwardOpenIsWatched() {
        val growing = file(Fake(safe = 1000))
        assertNull(growing.opened(0L))
        growing.readTo(600L)
        assertNull(growing.opened(600L))
        assertNull(growing.opened(900L))
        assertNotNull(growing.opened(100L))
    }

    @Test
    fun neverReadsPastTheSafePrefixAndWaitsForMoreBytes() {
        val fake = Fake(safe = 300)
        var pauses = 0
        val connection = FakeConnection("GET /p HTTP/1.1\r\nRange: bytes=0-499\r\n\r\n")
        val responder = GrowingFileResponder(file(fake), "/p", pause = {
            pauses++
            // The download delivers the rest only after the responder has waited.
            if (pauses == 3) fake.safe = 1000
            true
        })
        responder.respond(connection)
        assertTrue(pauses >= 3)
        assertEquals(500, bodyOf(connection).size)
        // No read ever touched a byte beyond what was safe at the time: the first read ends at 300.
        assertEquals(0L to 300, fake.reads.first())
        assertEquals(List(500) { (it % 251).toByte() }, bodyOf(connection).toList())
    }

    @Test
    fun aStoppedDownloadEndsTheStreamAfterTheGrace() {
        val fake = Fake(safe = 300, running = false)
        val connection = FakeConnection("GET /p HTTP/1.1\r\nRange: bytes=0-499\r\n\r\n")
        GrowingFileResponder(file(fake), "/p", pause = { true }, pollMs = 100, stoppedGraceMs = 1000).respond(connection)
        assertEquals(300, bodyOf(connection).size)
    }

    @Test
    fun aRunningDownloadKeepsTheConnectionWaitingUntilServerClose() {
        val fake = Fake(safe = 0)
        var pauses = 0
        val connection = FakeConnection("GET /p HTTP/1.1\r\n\r\n")
        GrowingFileResponder(file(fake), "/p", pause = { ++pauses < 50 }, stoppedGraceMs = 100).respond(connection)
        assertEquals(50, pauses)
        assertEquals(0, bodyOf(connection).size)
    }

    @Test
    fun unsatisfiableWrongPathAndHead() {
        val fake = Fake(safe = 600)
        fun run(head: String) = FakeConnection(head).also { GrowingFileResponder(file(fake), "/p", pause = { true }).respond(it) }
        assertTrue(run("GET /p HTTP/1.1\r\nRange: bytes=1000-\r\n\r\n").text().startsWith("HTTP/1.1 416"))
        assertTrue(run("GET /other HTTP/1.1\r\n\r\n").text().startsWith("HTTP/1.1 404"))
        assertTrue(run("POST /p HTTP/1.1\r\n\r\n").text().startsWith("HTTP/1.1 405"))
        val head = run("HEAD /p HTTP/1.1\r\n\r\n")
        assertTrue("Content-Length: 1000" in head.text())
        assertEquals(0, bodyOf(head).size)
        assertTrue(fake.reads.isEmpty())
    }
}

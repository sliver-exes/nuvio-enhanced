package com.nuvio.app.features.downloads

import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A server that never honours Range: every request gets the whole file, cut off after the next limit in [cutAfter]. */
private class NoRangeServer(private val bodies: List<ByteArray>, private val cutAfter: List<Int?>) : AutoCloseable {
    private val socket = ServerSocket(0)
    private val served = AtomicInteger()
    val rangeHeaders = CopyOnWriteArrayList<String?>()
    val url: String get() = "http://127.0.0.1:${socket.localPort}/video.mkv"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { return@thread }
                client.use {
                    val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    var range: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
                    }
                    rangeHeaders += range
                    val attempt = served.getAndIncrement()
                    val body = bodies[minOf(attempt, bodies.lastIndex)]
                    val limit = cutAfter.getOrNull(attempt)?.coerceAtMost(body.size) ?: body.size
                    runCatching {
                        client.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: video/x-matroska\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body, 0, limit)
                            flush()
                        }
                    }
                }
            }
        }
    }

    override fun close() = socket.close()
}

class NoRangeCatchUpTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun randomBytes(size: Int, seed: Long) = ByteArray(size).also { Random(seed).nextBytes(it) }

    /** Runs transfers the way the scheduler does: retry on IOException, reset the budget on new bytes. */
    private fun download(server: NoRangeServer, part: File, progress: MutableList<Long>): Int = runBlocking {
        val sink = FileDownloadSink(part)
        var total: Long? = null
        var shown = 0L
        var retries = 0
        var maxRetries = 0
        var finished = false
        while (!finished) {
            var attemptStart: Long? = null
            try {
                transferAndroidDownload(
                    item = downloadItem(server.url).copy(totalBytes = total),
                    sink = sink,
                    validator = null,
                    onHeaders = { headerTotal, _ -> total = headerTotal },
                    onProgress = { bytes, newTotal ->
                        if (attemptStart == null) attemptStart = bytes
                        if (madeNewProgress(bytes, shown, attemptStart!!)) retries = 0
                        shown = bytes
                        total = newTotal
                        progress += bytes
                    },
                )
                finished = true
            } catch (error: IOException) {
                assertTrue(shouldRetryAndroidDownload(error, retries), "retries exhausted: $error")
                retries++
                maxRetries = maxOf(maxRetries, retries)
            }
        }
        maxRetries
    }

    @Test
    fun droppedStreamsCatchUpWithoutRestartingAndNeverGoBackwards() {
        val data = randomBytes(1_000_000, 1)
        NoRangeServer(listOf(data), listOf(300_000, 700_000)).use { server ->
            val part = File(temporary.newFolder(), "video.mkv.part")
            val progress = mutableListOf<Long>()
            val retriesUsed = download(server, part, progress)

            assertContentEquals(data, part.readBytes())
            assertEquals(listOf(null, "bytes=300000-", "bytes=700000-"), server.rangeHeaders.toList())
            assertEquals(progress.sorted(), progress, "progress went backwards")
            assertTrue(retriesUsed < 4)
        }
    }

    @Test
    fun differentBytesWithTheSameLengthRestartFromZero() {
        val old = randomBytes(500_000, 2)
        val replaced = randomBytes(500_000, 3)
        NoRangeServer(listOf(old, replaced), listOf(200_000)).use { server ->
            val part = File(temporary.newFolder(), "video.mkv.part")
            download(server, part, mutableListOf())
            assertContentEquals(replaced, part.readBytes())
        }
    }

    @Test
    fun changedLengthRestartsFromZero() {
        val old = randomBytes(500_000, 4)
        val replaced = randomBytes(400_000, 5)
        NoRangeServer(listOf(old, replaced), listOf(200_000)).use { server ->
            val part = File(temporary.newFolder(), "video.mkv.part")
            download(server, part, mutableListOf())
            assertContentEquals(replaced, part.readBytes())
        }
    }

    @Test
    fun attemptsThatAddNoNewBytesStillExhaustTheRetries() {
        val data = randomBytes(300_000, 6)
        // Every attempt is cut off inside the part that is already on disk.
        NoRangeServer(listOf(data), listOf(200_000) + List(10) { 150_000 }).use { server ->
            val part = File(temporary.newFolder(), "video.mkv.part")
            val failure = runCatching { download(server, part, mutableListOf()) }.exceptionOrNull()
            assertTrue(failure is AssertionError && failure.message!!.startsWith("retries exhausted"), "got $failure")
            assertEquals(200_000L, part.length())
        }
    }
}

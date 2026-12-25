package com.nuvio.app.features.downloads

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidDownloadTransferTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun resumesPartialFileWithRangeAndValidator(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-10/11")
                .setHeader("ETag", "\"version-1\"").setBody(" world"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("hello")

            transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(File(directory, "video.mkv.part")),
                "\"version-1\"", onHeaders = { _, _ -> }, onProgress = { _, _ -> })

            assertEquals("hello world", File(directory, "video.mkv.part").readText())
            val request = server.takeRequest()
            assertEquals("bytes=5-", request.getHeader("Range"))
            assertEquals("\"version-1\"", request.getHeader("If-Range"))
            assertEquals("identity", request.getHeader("Accept-Encoding"))
            assertEquals("Bearer test", request.getHeader("Authorization"))
        }
    }

    @Test
    fun ignoredRangeRestartsInsteadOfAppending(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("new file"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(File(directory, "video.mkv.part")),
                null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("new file", File(directory, "video.mkv.part").readText())
        }
    }

    @Test
    fun unsatisfiedRangeRetriesFromZero(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(MockResponse().setBody("replacement"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(File(directory, "video.mkv.part")),
                null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("replacement", File(directory, "video.mkv.part").readText())
            assertEquals("bytes=10-", server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test
    fun mismatchedRangeRestartsInsteadOfSplicingBytes(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-4/5").setBody("bad"))
            server.enqueue(MockResponse().setBody("fresh"))
            val directory = temporary.newFolder()
            val partial = File(directory, "video.mkv.part").apply { writeText("hello") }
            transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(partial), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("fresh", partial.readText())
            assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test
    fun partialThatIsAlreadyTheWholeFileIsNotDownloadedAgain(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */5"))
            val directory = temporary.newFolder()
            val partial = File(directory, "video.mkv.part").apply { writeText("hello") }
            transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(partial), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("hello", partial.readText())
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun otherSourceWithSameBytesResumes(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-4/11").setBody("hello"))
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-10/11").setBody(" world"))
            val directory = temporary.newFolder()
            val partial = File(directory, "video.mkv.part").apply { writeText("hello") }
            val item = downloadItem(server.url("/video").toString()).copy(resumeFromFileName = "old.mkv", totalBytes = 11L)
            transferAndroidDownload(item, FileDownloadSink(partial), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("hello world", partial.readText())
        }
    }

    @Test
    fun otherSourceWithDifferentBytesStartsOver(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-4/11").setBody("HELLO"))
            server.enqueue(MockResponse().setBody("HELLO WORLD"))
            val directory = temporary.newFolder()
            val partial = File(directory, "video.mkv.part").apply { writeText("hello") }
            val item = downloadItem(server.url("/video").toString()).copy(resumeFromFileName = "old.mkv", totalBytes = 11L)
            transferAndroidDownload(item, FileDownloadSink(partial), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("HELLO WORLD", partial.readText())
        }
    }

    @Test
    fun truncatedResponseNeverBecomesCompletedFile(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abcdefghij").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            val directory = temporary.newFolder()
            assertFailsWith<IOException> {
                transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(File(directory, "video.mkv.part")),
                    null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertFalse(File(directory, "video.mkv").exists())
            assertTrue(File(directory, "video.mkv.part").length() < 10)
        }
    }

    @Test
    fun cancellationClosesBlockedSocketPromptlyAndKeepsPartialBytes(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abcdefghij").throttleBody(1, 10, TimeUnit.SECONDS))
            val directory = temporary.newFolder()
            val task = async(Dispatchers.Default) {
                transferAndroidDownload(downloadItem(server.url("/video").toString()),
                FileDownloadSink(File(directory, "video.mkv.part")),
                    null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            withTimeout(5_000) {
                while (File(directory, "video.mkv.part").length() == 0L) delay(10)
            }
            withTimeout(2_000) { task.cancelAndJoin() }
            assertEquals(1L, File(directory, "video.mkv.part").length())
            assertFalse(File(directory, "video.mkv").exists())
        }
    }

    @Test
    fun webPageBodyFailsInsteadOfCompleting(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<!DOCTYPE html><html>link expired</html>"))
            val directory = temporary.newFolder()
            val part = File(directory, "video.mkv.part")
            assertFailsWith<DownloadNotMediaException> {
                transferAndroidDownload(downloadItem(server.url("/video").toString()),
                    FileDownloadSink(part), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertFalse(part.exists())
        }
    }

    @Test
    fun htmlFirstChunkUnderMediaTypeFailsBeforeAnythingIsWritten(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
                .setBody("<html><body>link expired</body></html>"))
            val directory = temporary.newFolder()
            val part = File(directory, "video.mkv.part")
            assertFailsWith<DownloadNotMediaException> {
                transferAndroidDownload(downloadItem(server.url("/video").toString()),
                    FileDownloadSink(part), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertFalse(part.exists() && part.length() > 0L)
        }
    }

    @Test
    fun octetStreamPageBodyIsCaughtByTheFinalCheck() {
        val part = File(temporary.newFolder(), "video.mkv.part")
        part.writeText("  {\"error\":\"expired\"}")
        assertFailsWith<DownloadNotMediaException> { verifyNotWebPage(FileDownloadSink(part)) }
        part.writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1, 2, 3))
        verifyNotWebPage(FileDownloadSink(part))
    }

    @Test
    fun resumeAfterEveryCutPointRebuildsTheExactBytes(): Unit = runBlocking {
        for (size in listOf(1, 2, 7, 64, 1_000, 65_536, 65_537, 200_000)) {
            val data = ByteArray(size) { (it * 31 + 7).toByte() }
            MockWebServer().use { server ->
                server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                    var first = true
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val range = request.getHeader("Range")
                        val start = range?.let { Regex("bytes=(\\d+)-").matchEntire(it)!!.groupValues[1].toInt() } ?: 0
                        val body = okio.Buffer().write(data.copyOfRange(start, size))
                        val response = if (range == null) MockResponse() else MockResponse().setResponseCode(206)
                            .setHeader("Content-Range", "bytes $start-${size - 1}/$size")
                        response.setHeader("ETag", "\"v1\"").setBody(body)
                        // The first connection dies half way through, like a pause or a dropped network.
                        if (first && size > 1) response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                        first = false
                        return response
                    }
                }
                val part = File(temporary.newFolder(), "video.mkv.part")
                val item = downloadItem(server.url("/video").toString())
                if (size > 1) {
                    assertFailsWith<IOException> {
                        transferAndroidDownload(item, FileDownloadSink(part), "\"v1\"",
                            onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                    }
                    assertTrue(part.length() < size, "size $size: cut left ${part.length()} bytes")
                    assertTrue(data.copyOf(part.length().toInt()).contentEquals(part.readBytes()), "size $size: cut bytes differ")
                }
                val kept = part.length()
                val log = mutableListOf<String>()
                transferAndroidDownload(item, FileDownloadSink(part), "\"v1\"",
                    log = { log += it }, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                assertTrue(data.contentEquals(part.readBytes()), "size $size: resumed file differs from the source")
                verifyDownloadedSize(FileDownloadSink(part), size.toLong())
                if (kept > 0L) {
                    assertTrue(log.any { "offset=$kept" in it && "HTTP 206" in it && "bytes $kept-" in it }, "size $size: $log")
                }
            }
        }
    }

    @Test
    fun sizeCheckRejectsShortAndLongFiles() {
        val part = File(temporary.newFolder(), "video.mkv.part")
        part.writeBytes(ByteArray(10))
        verifyDownloadedSize(FileDownloadSink(part), 10L)
        verifyDownloadedSize(FileDownloadSink(part), null)
        val short = assertFailsWith<DownloadIncompleteException> { verifyDownloadedSize(FileDownloadSink(part), 11L) }
        assertTrue("10 of 11" in short.message.orEmpty())
        assertFailsWith<DownloadIncompleteException> { verifyDownloadedSize(FileDownloadSink(part), 9L) }
        assertTrue(shouldRetryAndroidDownload(short, 0))
    }

    @Test
    fun retryPolicyDistinguishesTransientAndPermanentFailures() {
        assertFalse(shouldRetryAndroidDownload(DownloadNotMediaException(), 0))
        assertTrue(shouldRetryAndroidDownload(IOException("connection lost"), 0))
        assertTrue(shouldRetryAndroidDownload(DownloadHttpException(503), 0))
        assertTrue(shouldRetryAndroidDownload(DownloadHttpException(429), 0))
        assertFalse(shouldRetryAndroidDownload(DownloadHttpException(403), 0))
        assertFalse(shouldRetryAndroidDownload(IOException("connection lost"), 4))
    }
}

internal fun downloadItem(url: String = "https://example.com/video.mkv", id: String = "test-download") = DownloadItem(
    id = id,
    contentType = "movie",
    parentMetaId = "test-movie",
    parentMetaType = "movie",
    videoId = "test-movie",
    title = "Download test",
    streamTitle = "Test video",
    providerName = "Test",
    sourceUrl = url,
    sourceHeaders = mapOf("Authorization" to "Bearer test"),
    fileName = "video.mkv",
    status = DownloadStatus.Downloading,
    createdAtEpochMs = 1L,
    updatedAtEpochMs = 1L,
)

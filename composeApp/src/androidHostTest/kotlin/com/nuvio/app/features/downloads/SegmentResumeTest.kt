package com.nuvio.app.features.downloads

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Segmented runs on a tiny file: the size limits are injected so MockWebServer can serve it. */
class SegmentResumeTest {
    @get:Rule val temporary = TemporaryFolder()

    private val data = ByteArray(100) { (it * 7 + 3).toByte() }
    private val etag = "\"v1\""
    private val ranges = CopyOnWriteArrayList<String>()

    /** Serves [data] with Range support; [slowBody] throttles bodies so a run can be stopped mid-way. */
    private fun rangeServer(tag: String = etag, slowBody: Boolean = false) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val header = request.getHeader("Range") ?: return MockResponse().setBody(okio.Buffer().write(data))
                ranges += header
                val match = Regex("bytes=(\\d+)-(\\d*)").matchEntire(header)!!
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toIntOrNull() ?: (data.size - 1)
                val body = okio.Buffer().write(data.copyOfRange(start, end + 1))
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${data.size}")
                    .setHeader("ETag", tag)
                    .setBody(body)
                    .also { if (slowBody) it.throttleBody(1, 100, TimeUnit.MILLISECONDS) }
            }
        }
    }

    private fun segmentItem(url: String) = downloadItem(url).copy(totalBytes = data.size.toLong())

    private val plan = planDownloadSegments(0, 100, maxParts = 4, minSegmentBytes = 16)

    /** A part file holding [done] bytes of each segment in place and zeros elsewhere, like a stopped run. */
    private fun partWith(done: List<Long>, garbage: Boolean = false): File {
        val file = File(temporary.newFolder(), "video.mkv.part")
        val length = plan.indices.filter { done[it] > 0 }.maxOf { plan[it].start + done[it] }.toInt()
        val bytes = ByteArray(length)
        plan.forEachIndexed { index, segment ->
            for (i in 0 until done[index].toInt()) bytes[segment.start.toInt() + i] = if (garbage && index > 0) 0x55 else data[segment.start.toInt() + i]
        }
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun planUsedByTheTestsHasFourSegments() {
        assertEquals(4, plan.size)
        assertEquals(25L, plan[0].length)
    }

    @Test
    fun stateIsResumableOnlyAgainstTheSameFile() {
        val state = SegmentState(plan, listOf(10, 0, 5, 0), 100, etag)
        assertEquals(10L, state.prefix)
        assertEquals(15L, state.receivedBytes)
        assertTrue(state.isResumable(100, 55))
        assertTrue(!state.isResumable(100, 54))
        assertTrue(!state.isResumable(101, 55))
        assertTrue(!state.isResumable(null, 55))
        assertTrue(!state.copy(done = listOf(10, 0, 5)).isResumable(100, 55))
        assertTrue(!state.copy(done = listOf(26, 0, 5, 0)).isResumable(100, 55))
    }

    @Test
    fun resumeContinuesEachSegmentWhereItStopped(): Unit = runBlocking {
        rangeServer().use { server ->
            server.start()
            val part = partWith(listOf(10, 0, 5, 0))
            val progress = CopyOnWriteArrayList<Long>()
            val states = CopyOnWriteArrayList<SegmentState?>()
            val safe = CopyOnWriteArrayList<Long?>()
            transferAndroidDownload(
                item = segmentItem(server.url("/video").toString()),
                sink = FileDownloadSink(part),
                validator = etag,
                safeOffset = 10L,
                segmentState = SegmentState(plan, listOf(10, 0, 5, 0), 100, etag),
                onSegmentState = { states += it },
                onSafeOffset = { safe += it },
                segmentedMinTotalBytes = 64,
                minSegmentBytes = 16,
                onHeaders = { _, _ -> },
                onProgress = { bytes, _ -> progress += bytes },
            )
            assertTrue(data.contentEquals(part.readBytes()))
            // Never shows less than what the stopped run had received.
            assertEquals(15L, progress.first())
            assertEquals(progress.sorted(), progress.toList())
            assertEquals(100L, progress.last())
            // Each segment asks only for its own missing bytes; nothing already on disk is fetched again.
            val fetched = ranges.map { it.removePrefix("bytes=") }.toSet()
            assertTrue("10-" in fetched, "probe from the prefix: $fetched")
            assertTrue("10-24" in fetched && "25-49" in fetched && "55-74" in fetched && "75-99" in fetched, "$fetched")
            assertTrue(ranges.none { it.startsWith("bytes=0-") })
            assertNull(states.last())
            assertNull(safe.last())
        }
    }

    @Test
    fun savedSegmentsAreDroppedWhenTheSourceChanged(): Unit = runBlocking {
        rangeServer(tag = "\"v2\"").use { server ->
            server.start()
            val part = partWith(listOf(10, 0, 5, 0), garbage = true)
            val states = CopyOnWriteArrayList<SegmentState?>()
            transferAndroidDownload(
                item = segmentItem(server.url("/video").toString()),
                sink = FileDownloadSink(part),
                validator = etag,
                safeOffset = 10L,
                segmentState = SegmentState(plan, listOf(10, 0, 5, 0), 100, etag),
                onSegmentState = { states += it },
                segmentedMinTotalBytes = 64,
                minSegmentBytes = 16,
                onHeaders = { _, _ -> },
                onProgress = { _, _ -> },
            )
            assertTrue(data.contentEquals(part.readBytes()))
            // The first thing a mismatch does is forget the state and cut back to the prefix.
            assertNull(states.first())
        }
    }

    @Test
    fun adoptedFileIsCutToItsPrefixEvenWhenSegmentsAreSaved(): Unit = runBlocking {
        rangeServer().use { server ->
            server.start()
            // Bytes past the prefix are not what the new source serves; they must not survive.
            val part = partWith(listOf(10, 0, 5, 0), garbage = true)
            transferAndroidDownload(
                item = segmentItem(server.url("/video").toString()).copy(resumeFromFileName = "old.mkv"),
                sink = FileDownloadSink(part),
                validator = null,
                safeOffset = 10L,
                segmentState = SegmentState(plan, listOf(10, 0, 5, 0), 100, etag),
                segmentedMinTotalBytes = 64,
                minSegmentBytes = 16,
                onHeaders = { _, _ -> },
                onProgress = { _, _ -> },
            )
            assertTrue(data.contentEquals(part.readBytes()))
        }
    }

    @Test
    fun stoppedRunKeepsEverySegmentsProgress(): Unit = runBlocking {
        rangeServer(slowBody = true).use { server ->
            server.start()
            val part = File(temporary.newFolder(), "video.mkv.part")
            val sink = FileDownloadSink(part)
            val states = CopyOnWriteArrayList<SegmentState?>()
            val safe = CopyOnWriteArrayList<Long?>()
            val job = async(Dispatchers.IO) {
                downloadSegments(
                    item = segmentItem(server.url("/video").toString()),
                    sink = sink, client = downloadHttpClient, validator = etag,
                    segments = plan, from = 0, total = 100,
                    onProgress = { _, _ -> },
                    onSafeOffset = { safe += it },
                    onSegmentState = { states += it },
                )
            }
            // Wait for the 1 s tick to record some progress in at least two segments.
            withTimeout(10_000) {
                while (states.none { s -> s != null && s.done.count { it > 0 } >= 2 }) delay(50)
            }
            job.cancelAndJoin()
            val kept = assertNotNull(states.last())
            assertTrue(kept.done.count { it > 0 } >= 2)
            // Nothing was cut back: the file still reaches the furthest byte any segment wrote.
            val furthest = plan.indices.filter { kept.done[it] > 0 }.maxOf { plan[it].start + kept.done[it] }
            assertTrue(part.length() >= furthest, "file ${part.length()} < $furthest")
            assertTrue(kept.isResumable(100, part.length()))
            assertEquals(kept.prefix, safe.last())
            // A later run finishes the file without fetching what is already there.
            ranges.clear()
            val progress = CopyOnWriteArrayList<Long>()
            val finished = withContext(Dispatchers.IO) {
                downloadSegments(
                    item = segmentItem(server.url("/video").toString()),
                    sink = sink, client = downloadHttpClient, validator = etag,
                    segments = kept.segments, from = kept.from, total = 100,
                    onProgress = { bytes, _ -> progress += bytes },
                    onSafeOffset = {},
                    initialDone = kept.done,
                )
            }
            assertNull(finished.error)
            assertTrue(data.contentEquals(part.readBytes()))
            assertTrue(progress.first() >= kept.receivedBytes)
            assertEquals(progress.sorted(), progress.toList())
            kept.done.forEachIndexed { index, done ->
                if (done > 0L) assertTrue(ranges.none { it.startsWith("bytes=${plan[index].start}-") },
                    "segment $index re-fetched from its start: $ranges")
            }
        }
    }
}

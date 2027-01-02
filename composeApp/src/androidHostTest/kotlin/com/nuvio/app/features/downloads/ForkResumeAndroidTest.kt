package com.nuvio.app.features.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForkResumeAndroidTest {
    @get:Rule val temporary = TemporaryFolder()

    private val plan = planDownloadSegments(0, 100, maxParts = 4, minSegmentBytes = 16)

    @Test
    fun finishedRangesAreTheBytesOnDiskMerged() {
        assertEquals(listOf(0L to 10L, 50L to 55L), SegmentState(plan, listOf(10, 0, 5, 0), 100).finishedRanges())
        assertEquals(listOf(0L to 50L, 75L to 80L), SegmentState(plan, listOf(25, 25, 0, 5), 100).finishedRanges())
        assertEquals(emptyList(), SegmentState(plan, listOf(0, 0, 0, 0), 100).finishedRanges())
        // Bytes before the first segment count as one finished range with it.
        val later = planDownloadSegments(40, 100, maxParts = 3, minSegmentBytes = 16)
        assertEquals(listOf(0L to 50L), SegmentState(later, listOf(10, 0, 0), 100).finishedRanges())
    }

    @Test
    fun aNewTransferOfAdoptedFileKeepsTheFinishedRangesAndTheValidator() {
        val store = AndroidDownloadStore(temporary.newFolder())
        val old = store.begin(downloadItem().copy(fileName = "old.mkv", totalBytes = 100))
        store.update("old.mkv", old.generation) {
            it.copy(validator = "\"v1\"", safeOffset = 10L, segmentState = SegmentState(plan, listOf(10, 0, 5, 0), 100, "\"v1\""))
        }
        val adopted = store.begin(downloadItem(id = "new").copy(fileName = "new.mkv", resumeFromFileName = "old.mkv"), adoptedFrom = store.get("old.mkv"))
        assertEquals("\"v1\"", adopted.validator)
        assertEquals(10L, adopted.safeOffset)
        assertEquals(listOf(10L, 0L, 5L, 0L), assertNotNull(adopted.segmentState).done)
    }

    @Test
    fun aRefusalBurstShrinksTheGateOnceAndItNeverGoesUnderOne() {
        var now = 1_000L
        val gate = ConnectionGate(8) { now }
        assertEquals(4, gate.refuse())
        assertNull(gate.refuse(), "seven more refusals of the same burst count once")
        now += 2_500L
        assertEquals(2, gate.refuse())
        now += 2_500L
        assertEquals(1, gate.refuse())
        now += 2_500L
        assertNull(gate.refuse())
        assertEquals(1, gate.allowed)
    }

    @Test
    fun theGateOnlyLetsTheSharedNumberOfSegmentsRunAtOnce() = runBlocking {
        val gate = ConnectionGate(2)
        gate.acquire()
        gate.acquire()
        val third = java.util.concurrent.atomic.AtomicBoolean(false)
        val waiting = async(Dispatchers.Default) { gate.acquire(); third.set(true) }
        delay(200)
        assertTrue(!third.get())
        gate.release()
        waiting.await()
        assertTrue(third.get())
    }

    @Test
    fun sessionCookiesAreAddedToLaterRequestsButNeverOverrideTheLinksOwn() {
        val interceptor = SessionCookieInterceptor()
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(okhttp3.mockwebserver.MockResponse().setHeader("Set-Cookie", "sid=abc; Path=/").setBody("x"))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("y"))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("z"))
        server.use {
            it.start()
            val client = okhttp3.OkHttpClient.Builder().addNetworkInterceptor(interceptor).build()
            fun get(cookie: String?) = client.newCall(
                okhttp3.Request.Builder().url(it.url("/f")).apply { cookie?.let { c -> header("Cookie", c) } }.build(),
            ).execute().use { r -> r.body?.string() }
            get(null)
            get(null)
            get("sid=mine; a=b")
            val requests = (1..3).map { _ -> it.takeRequest() }
            assertNull(requests[0].getHeader("Cookie"))
            assertEquals("sid=abc", requests[1].getHeader("Cookie"))
            assertEquals("sid=mine; a=b", requests[2].getHeader("Cookie"))
        }
    }
}

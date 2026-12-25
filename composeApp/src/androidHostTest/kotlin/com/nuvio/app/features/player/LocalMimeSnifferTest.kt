package com.nuvio.app.features.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalMimeSnifferTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Test
    fun repeatedAndConcurrentLookupsOpenTheFileOnce() {
        val opens = AtomicInteger()
        val sniffer = LocalMimeSniffer(scope, cacheLimit = 8) {
            opens.incrementAndGet()
            Thread.sleep(50)
            "video/x-matroska"
        }
        val results = Array<String?>(3) { null }
        val workers = (0 until 3).map { i ->
            thread { results[i] = sniffer.lookup("content://a/1", waitMs = null) }
        }
        workers.forEach { it.join(5_000) }
        assertEquals(listOf("video/x-matroska", "video/x-matroska", "video/x-matroska"), results.toList())
        assertEquals("video/x-matroska", sniffer.lookup("content://a/1", waitMs = 0))
        assertEquals(1, opens.get())
    }

    @Test
    fun aFailedReadIsNotRepeated() {
        val opens = AtomicInteger()
        val sniffer = LocalMimeSniffer(scope, cacheLimit = 8) {
            opens.incrementAndGet()
            null
        }
        repeat(3) { assertNull(sniffer.lookup("file:///x.mkv", waitMs = null)) }
        assertEquals(1, opens.get())
    }

    @Test
    fun aSlowFileStallsTheMainThreadOnlyOnce() {
        val release = CountDownLatch(1)
        val sniffer = LocalMimeSniffer(scope, cacheLimit = 8) {
            release.await(5, TimeUnit.SECONDS)
            "video/mp4"
        }
        val first = System.nanoTime()
        assertNull(sniffer.lookup("content://slow", waitMs = 150))
        val firstMs = (System.nanoTime() - first) / 1_000_000
        val second = System.nanoTime()
        assertNull(sniffer.lookup("content://slow", waitMs = 150))
        val secondMs = (System.nanoTime() - second) / 1_000_000
        release.countDown()
        assert(firstMs >= 100) { "first lookup should wait, took $firstMs ms" }
        assert(secondMs < 50) { "second lookup must not wait, took $secondMs ms" }
    }
}

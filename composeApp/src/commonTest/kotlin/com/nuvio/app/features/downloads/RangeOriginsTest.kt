package com.nuvio.app.features.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 24L * 60 * 60 * 1000

private class MemoryStorage(var value: String? = null) : RangeOriginsStorage {
    var saves = 0
    override fun load() = value
    override fun save(value: String) {
        this.value = value
        saves++
    }
}

class RangeOriginsTest {
    private var time = 1_000_000L
    private val storage = MemoryStorage()

    private fun store(ttl: Long = 7 * DAY, capacity: Int = 200, backing: MemoryStorage = storage) =
        RangeOrigins(backing, { time }, ttl, capacity)

    @Test
    fun originIgnoresPathCaseAndDefaultPorts() {
        assertEquals("https://example.com:443", rangeOrigin("HTTPS://Example.com/a/b.mkv?x=1"))
        assertEquals("http://example.com:80", rangeOrigin("http://example.com"))
        assertEquals("http://example.com:8080", rangeOrigin("http://user:pw@example.com:8080/v?q=1#f"))
        assertEquals("https://[::1]:443", rangeOrigin("https://[::1]/v"))
        assertNull(rangeOrigin("file:///sdcard/a.mkv"))
        assertNull(rangeOrigin("not a url"))
    }

    @Test
    fun verdictFollowsTheResponse() {
        assertEquals(true, rangeVerdict(206, null, "bytes 0-9/10"))
        assertEquals(true, rangeVerdict(200, "bytes", null))
        assertEquals(false, rangeVerdict(200, null, null))
        assertNull(rangeVerdict(404, null, null))
    }

    @Test
    fun onlyARangeCapableOriginIsKnown() {
        val origins = store()
        assertFalse(origins.isRangeCapable("https://a.example/v.mkv"))
        origins.record("https://a.example/v.mkv", rangeCapable = true)
        origins.record("https://b.example/v.mkv", rangeCapable = false)
        assertTrue(origins.isRangeCapable("https://a.example/other.mp4"))
        assertFalse(origins.isRangeCapable("https://a.example:8443/v.mkv"))
        assertFalse(origins.isRangeCapable("https://b.example/v.mkv"))
    }

    @Test
    fun entriesExpireAfterTheTimeLimit() {
        val origins = store()
        origins.record("https://a.example/v", true)
        time += 7 * DAY
        assertTrue(origins.isRangeCapable("https://a.example/v"))
        time += 1
        assertFalse(origins.isRangeCapable("https://a.example/v"))
    }

    @Test
    fun theOldestUsedOriginGoesWhenFull() {
        val origins = store(capacity = 3)
        listOf("a", "b", "c").forEach { origins.record("https://$it.example/", true) }
        assertTrue(origins.isRangeCapable("https://a.example/"))
        origins.record("https://d.example/", true)
        assertFalse(origins.isRangeCapable("https://b.example/"))
        listOf("a", "c", "d").forEach { assertTrue(origins.isRangeCapable("https://$it.example/")) }
    }

    @Test
    fun invalidateForgetsTheOrigin() {
        val origins = store()
        origins.record("https://a.example/", true)
        origins.invalidate("https://a.example/x")
        assertFalse(origins.isRangeCapable("https://a.example/"))
        assertFalse(storage.value!!.contains("a.example"))
    }

    @Test
    fun aNewAnswerReplacesTheOldOne() {
        val origins = store()
        origins.record("https://a.example/", true)
        origins.record("https://a.example/", false)
        assertFalse(origins.isRangeCapable("https://a.example/"))
    }

    @Test
    fun answersSurviveARestartAndExpireThere() {
        store().apply {
            record("https://a.example/", true)
            record("https://b.example/", false)
        }
        assertTrue(store().isRangeCapable("https://a.example/"))
        time += 8 * DAY
        assertFalse(store().isRangeCapable("https://a.example/"))
    }

    @Test
    fun anOverfullOrDamagedStoredCopyIsTrimmed() {
        val backing = MemoryStorage("R $time https://a.example:443\ngarbage\nX 1 y\nR $time https://b.example:443\nR $time https://c.example:443")
        val origins = store(capacity = 2, backing = backing)
        assertFalse(origins.isRangeCapable("https://a.example/"))
        assertTrue(origins.isRangeCapable("https://b.example/"))
        assertTrue(origins.isRangeCapable("https://c.example/"))
    }

    @Test
    fun repeatingTheSameAnswerDoesNotRewriteStorageUntilItIsADayOld() {
        val origins = store()
        origins.record("https://a.example/", true)
        origins.record("https://a.example/", true)
        assertEquals(1, storage.saves)
        time += DAY
        origins.record("https://a.example/", true)
        assertEquals(2, storage.saves)
    }

    @Test
    fun playerResponseRecordsRangeSupportAndForgetsAClaimItContradicts() {
        val url = "https://player-observe.example/v.mkv"
        try {
            observePlayerResponse(url, "bytes", null)
            assertTrue(rangeOrigins.isRangeCapable(url))
            observePlayerResponse(url, null, null)
            assertFalse(rangeOrigins.isRangeCapable(url))
        } finally {
            rangeOrigins.invalidate(url)
        }
    }

    // Real time on purpose: runTest's virtual clock skips SeekCaches.prepare's 8 s probe timeout (withTimeoutOrNull) at once,
    // before the probe job, which runs on its own real dispatcher, has called the client (run 52058954620: expected 1 but was 0).
    @Test
    fun aKnownRangeOriginSkipsTheProbeAndAnUnknownOneRunsIt() = runTest {
        withContext(Dispatchers.Default) {
            val known = "https://probe-skip.example/v.mkv"
            val unknown = "https://probe-run.example/v.mkv"
            rangeOrigins.record(known, true)
            try {
                var opened = 0
                val client = { opened++; error("probe") }
                assertNull(SeekCaches.prepare(known, emptyMap(), SeekCacheSetting.Auto, client))
                assertEquals(0, opened)
                SeekCaches.prepare(unknown, emptyMap(), SeekCacheSetting.Auto, client)
                assertEquals(1, opened)
            } finally {
                rangeOrigins.invalidate(known)
            }
        }
    }
}

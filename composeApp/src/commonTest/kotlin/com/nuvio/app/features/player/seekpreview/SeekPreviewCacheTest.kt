package com.nuvio.app.features.player.seekpreview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeekPreviewCacheTest {
    @Test
    fun bucketsRoundToTheNearestStepAndClampToTheDuration() {
        // 2 h title: 7.2 s per bucket would exceed the 5 s cap, so the step is 5 s.
        val duration = 7_200_000L
        assertEquals(10_000L, bucketFor(12_400L, duration))
        assertEquals(15_000L, bucketFor(12_600L, duration))
        assertEquals(duration, bucketFor(duration + 4_000L, duration))
        // A 10 min clip falls back to the 1 s floor.
        assertEquals(61_000L, bucketFor(60_600L, 600_000L))
    }

    @Test
    fun nearbyPositionsShareABucket() {
        val duration = 5_400_000L
        assertEquals(bucketFor(100_000L, duration), bucketFor(101_900L, duration))
    }

    @Test
    fun evictsTheLeastRecentlyUsedFrame() {
        val cache = SeekPreviewCache<String>(maxEntries = 2)
        cache.put(1_000L, "a")
        cache.put(2_000L, "b")
        assertEquals("a", cache.get(1_000L))
        cache.put(3_000L, "c")
        assertTrue(1_000L in cache)
        assertTrue(3_000L in cache)
        assertTrue(2_000L !in cache)
        assertEquals(2, cache.size)
    }

    @Test
    fun peekDoesNotRefreshRecency() {
        val cache = SeekPreviewCache<String>(maxEntries = 2)
        cache.put(1_000L, "a")
        cache.put(2_000L, "b")
        assertEquals("a", cache.peek(1_000L))
        cache.put(3_000L, "c")
        assertNull(cache.peek(1_000L))
    }

    @Test
    fun nearestPicksTheClosestBucket() {
        val cache = SeekPreviewCache<String>(maxEntries = 8)
        assertNull(cache.nearest(5_000L))
        cache.put(10_000L, "a")
        cache.put(30_000L, "b")
        assertEquals(10_000L to "a", cache.nearest(19_000L))
        assertEquals(30_000L to "b", cache.nearest(21_000L))
    }

    @Test
    fun requestsAreThrottledToTheAskInterval() {
        assertEquals(0L, requestWaitMs(sinceLastRequestMs = null, intervalMs = 80L))
        assertEquals(60L, requestWaitMs(sinceLastRequestMs = 20L, intervalMs = 80L))
        assertEquals(0L, requestWaitMs(sinceLastRequestMs = 80L, intervalMs = 80L))
        assertEquals(0L, requestWaitMs(sinceLastRequestMs = 500L, intervalMs = 80L))
    }
}

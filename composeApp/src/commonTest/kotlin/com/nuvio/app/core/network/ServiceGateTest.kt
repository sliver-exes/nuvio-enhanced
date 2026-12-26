package com.nuvio.app.core.network

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServiceGateTest {
    @Test
    fun slotsStayUnderEveryRule() {
        val limiter = SlotLimiter(listOf(LimitRule(3, 1_000)))
        val waits = (1..7).map { limiter.reserve(0) }
        // Three at once, then three a second later, then the seventh another second after that.
        assertEquals(listOf(0L, 0L, 0L, 1_000L, 1_000L, 1_000L, 2_000L), waits)
    }

    @Test
    fun bothRulesApply() {
        val limiter = SlotLimiter(listOf(LimitRule(2, 1_000), LimitRule(3, 10_000)))
        val waits = (1..4).map { limiter.reserve(0) }
        // The per-second rule gives 0,0,1000; the 3-per-10 s rule pushes the fourth to 10 000.
        assertEquals(listOf(0L, 0L, 1_000L, 10_000L), waits)
    }

    @Test
    fun anIdleLimiterAllowsAtOnceAgain() {
        val limiter = SlotLimiter(listOf(LimitRule(1, 1_000)))
        assertEquals(0L, limiter.reserve(0))
        assertEquals(1_000L, limiter.reserve(0))
        assertEquals(0L, limiter.reserve(60_000))
    }

    @Test
    fun everyServiceIsMatchedByHostOnly() {
        assertEquals(GatedService.Tmdb, GatedService.forUrl("https://api.themoviedb.org/3/search/multi?query=x"))
        assertEquals(GatedService.Trakt, GatedService.forUrl("https://api.trakt.tv/sync/watched"))
        assertEquals(GatedService.AniList, GatedService.forUrl("https://graphql.anilist.co"))
        assertEquals(GatedService.Kitsu, GatedService.forUrl("https://kitsu.io/api/edge/anime"))
        assertNull(GatedService.forUrl("https://example.com/?u=https://api.trakt.tv/"))
        assertNull(GatedService.forUrl("https://evilapi.trakt.tv.example.com/x"))
        assertNull(GatedService.forUrl("https://image.tmdb.org/t/p/w342/a.jpg"))
        assertNull(GatedService.forUrl("not a url"))
    }

    @Test
    fun everyLimitIsUnderTheDocumentedOne() {
        assertTrue(GatedService.Tmdb.readBucket!!.refillPerSec < 40)
        val ani = GatedService.AniList.reads.first { it.windowMs == 60_000L }
        assertTrue(ani.count < 30)
        // Sustained, 5 minutes of refill is 900 reads, under the 1000 per 5 minutes Trakt documents.
        assertTrue(GatedService.Trakt.readBucket!!.refillPerSec * 300 < 1_000)
        assertTrue(GatedService.Trakt.writeBucket!!.refillPerSec <= 1.0)
    }

    @Test
    fun retryAfterIsHonouredAndCapped() {
        assertEquals(12_000L, RateLimitPolicy.cooldownMs("12", 0))
        assertEquals(RateLimitPolicy.MAX_COOLDOWN_MS, RateLimitPolicy.cooldownMs("99999", 0))
        assertEquals(RateLimitPolicy.DEFAULT_COOLDOWN_MS, RateLimitPolicy.cooldownMs(null, 0))
        assertEquals(RateLimitPolicy.DEFAULT_COOLDOWN_MS, RateLimitPolicy.cooldownMs("soon", 0))
        assertEquals(1_000L, RateLimitPolicy.cooldownMs("0", 0))
        assertTrue(RateLimitPolicy.isLimited(429, null))
        assertTrue(RateLimitPolicy.isLimited(503, "30"))
        assertFalse(RateLimitPolicy.isLimited(503, null))
        assertFalse(RateLimitPolicy.isLimited(200, "30"))
    }

    @Test
    fun aCooldownHoldsBackEveryCaller() = runTest {
        var now = 0L
        val pauses = ArrayList<Long>()
        val limiter = ServiceLimiter(GatedService.Tmdb, { now }, { ms -> pauses += ms; now += ms })
        limiter.acquire(write = false)
        assertTrue(pauses.isEmpty())
        limiter.coolDown("10")
        limiter.acquire(write = false)
        assertEquals(10_000L, pauses.sum())
        assertEquals(10_000L, now)
    }

    @Test
    fun aBurstNeverWaitsThenTheRefillPaces() {
        val bucket = TokenBucket(100, 30.0)
        val burst = (1..100).map { bucket.reserve(0) }
        assertTrue(burst.all { it == 0L })
        // The 101st waits one refill interval (1000 / 30 ms, rounded up); the 103rd is queued behind two others.
        assertEquals(34L, bucket.reserve(0))
        assertEquals(67L, bucket.reserve(0))
        assertEquals(100L, bucket.reserve(0))
    }

    @Test
    fun aBucketRefillsWhileIdle() {
        val bucket = TokenBucket(100, 3.0)
        repeat(100) { bucket.reserve(0) }
        assertEquals(334L, bucket.reserve(0))
        // Ten idle seconds give back 30 tokens, minus the one that is still owed.
        assertEquals(0L, bucket.reserve(10_000))
        // Never more than the capacity, however long it was idle.
        val idle = TokenBucket(5, 3.0)
        assertEquals(0L, idle.reserve(0))
        assertTrue((1..5).map { idle.reserve(1_000_000) }.all { it == 0L })
        assertTrue(idle.reserve(1_000_000) > 0L)
    }

    @Test
    fun aNormalTraktAndTmdbLoadIsNeverQueued() = runTest {
        for (service in listOf(GatedService.Trakt, GatedService.Tmdb)) {
            val pauses = ArrayList<Long>()
            val limiter = ServiceLimiter(service, { 0L }, { pauses += it })
            repeat(100) { limiter.acquire(write = false) }
            assertTrue(pauses.isEmpty(), service.label)
        }
        assertEquals(100, GatedService.Trakt.readBucket?.capacity)
        assertEquals(3.0, GatedService.Trakt.readBucket?.refillPerSec)
        assertEquals(100, GatedService.Tmdb.readBucket?.capacity)
        assertEquals(30.0, GatedService.Tmdb.readBucket?.refillPerSec)
    }
}

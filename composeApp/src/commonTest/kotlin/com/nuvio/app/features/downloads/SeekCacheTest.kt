package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MB = 1024L * 1024
private const val GB = 1024L * MB

class SeekCacheDecisionTest {
    @Test
    fun enoughFreeSpaceCachesTheWholeFile() {
        assertEquals(SeekCacheMode.Full, decideSeekCache(SeekCacheSetting.Auto, 1_400 * MB, 10 * GB))
    }

    @Test
    fun budgetEqualToTheFileSizeIsFull() {
        assertEquals(SeekCacheMode.Full, decideSeekCache(SeekCacheSetting.Auto, 1 * GB, 1 * GB + SEEK_CACHE_RESERVE_BYTES))
    }

    @Test
    fun theReserveIsAlwaysLeftFree() {
        // 3 GB free leaves 2.5 GB for a 4 GB file: a window of that size.
        assertEquals(SeekCacheMode.Window(3 * GB - SEEK_CACHE_RESERVE_BYTES), decideSeekCache(SeekCacheSetting.Auto, 4 * GB, 3 * GB))
    }

    @Test
    fun windowNeedsAtLeastTwoHundredMegabytes() {
        val free = SEEK_CACHE_RESERVE_BYTES + SEEK_CACHE_MIN_WINDOW_BYTES
        assertEquals(SeekCacheMode.Window(SEEK_CACHE_MIN_WINDOW_BYTES), decideSeekCache(SeekCacheSetting.Auto, 4 * GB, free))
        assertEquals(SeekCacheMode.None, decideSeekCache(SeekCacheSetting.Auto, 4 * GB, free - 1))
    }

    @Test
    fun noRoomAtAllGivesNoCache() {
        assertEquals(SeekCacheMode.None, decideSeekCache(SeekCacheSetting.Auto, 4 * GB, 100 * MB))
    }

    @Test
    fun theSettingCapsTheBudget() {
        assertEquals(SeekCacheMode.Window(2 * GB), decideSeekCache(SeekCacheSetting.Gb2, 4 * GB, 50 * GB))
        assertEquals(SeekCacheMode.Window(5 * GB), decideSeekCache(SeekCacheSetting.Gb5, 8 * GB, 50 * GB))
        // A file under the cap is still cached whole.
        assertEquals(SeekCacheMode.Full, decideSeekCache(SeekCacheSetting.Gb2, 1_400 * MB, 50 * GB))
    }

    @Test
    fun offAndUnknownInputsGiveNoCache() {
        assertEquals(SeekCacheMode.None, decideSeekCache(SeekCacheSetting.Off, 1 * GB, 50 * GB))
        assertEquals(SeekCacheMode.None, decideSeekCache(SeekCacheSetting.Auto, 0L, 50 * GB))
        assertEquals(SeekCacheMode.None, decideSeekCache(SeekCacheSetting.Auto, 1 * GB, 0L))
    }

    @Test
    fun settingsRoundTripThroughStorage() {
        SeekCacheSetting.entries.forEach { assertEquals(it, SeekCacheSetting.fromStorage(it.storageValue)) }
        assertEquals(SeekCacheSetting.Auto, SeekCacheSetting.fromStorage("nonsense"))
    }

    @Test
    fun matroskaIsFoundByNameOrType() {
        assertTrue(isMatroskaSource(listOf(null, "Movie.MKV"), null))
        assertTrue(isMatroskaSource(listOf("x"), "video/x-matroska; charset=x"))
        assertFalse(isMatroskaSource(listOf("movie.mp4"), "video/mp4"))
    }

    @Test
    fun onlyAPlain200WithALengthIsANoRangeSource() {
        assertEquals(100L, noRangeLength(200, null, null, "100", "video/x-matroska"))
        assertNull(noRangeLength(206, null, "bytes 0-99/100", "100", null))
        assertNull(noRangeLength(200, "bytes", null, "100", null))
        assertNull(noRangeLength(200, null, null, null, null))
        assertNull(noRangeLength(200, null, null, "100", "text/html"))
    }
}

class SeekCacheWindowTest {
    private val capacity = 1_000L

    private fun window(back: Long = 100L) = SeekCacheWindow(total = 10_000L, capacity = capacity, backBytes = back)

    private fun SeekCacheWindow.fill(bytes: Long) {
        var left = bytes
        while (left > 0) {
            val step = nextStep(frontier) as FetchStep.Store
            val n = minOf(left, step.bytes, 100L).toInt()
            stored(n)
            left -= n
        }
    }

    @Test
    fun ringSegmentsWrapAtTheEndOfTheFile() {
        assertEquals(listOf(RingSegment(900, 50)), ringSegments(1_900, 50, 1_000))
        assertEquals(listOf(RingSegment(950, 50), RingSegment(0, 30)), ringSegments(1_950, 80, 1_000))
        assertEquals(listOf(RingSegment(5, 10)), ringSegments(5, 10, 10_000))
    }

    @Test
    fun storingEvictsTheOldestBytes() {
        val w = window()
        w.request(0)
        w.fill(900)
        assertEquals(0L, w.low)
        assertEquals(900L, w.frontier)
        assertEquals(900L, w.availableAt(0))
    }

    @Test
    fun theFetcherStopsWhenItIsAWindowAheadOfThePlayhead() {
        val w = window()
        w.request(0)
        // room = capacity - back = 900 bytes ahead of the playhead
        w.fill(900)
        assertEquals(FetchStep.Wait, w.nextStep(900))
        // The playhead moving on makes room, and the oldest bytes (kept 100 behind it) are evicted.
        w.request(500)
        w.fill(500)
        assertEquals(1_400L, w.frontier)
        assertEquals(400L, w.low)
        assertTrue(w.low <= 500L - 100L)
    }

    @Test
    fun aReadInsideTheWindowIsServedAndOneBeforeItRestartsTheStream() {
        val w = window()
        w.request(0)
        w.fill(900)
        w.request(500)
        w.fill(500) // low = 400
        assertEquals(0L, w.request(100)) // evicted
        assertEquals(FetchStep.Reopen, w.nextStep(w.frontier))
        // The stream starts over at 0 and reads through to just before the position.
        assertEquals(0L, w.frontier)
        assertTrue(w.nextStep(0) is FetchStep.Store)
    }

    @Test
    fun aBackwardSeekSkipsToJustBeforeThePosition() {
        val w = window()
        w.request(0)
        w.fill(900)
        w.request(500)
        w.fill(500)
        w.request(300) // before low=400
        assertEquals(FetchStep.Reopen, w.nextStep(1_400))
        assertEquals(200L, w.low) // 300 - back
        assertEquals(200L, w.frontier)
        assertEquals(FetchStep.Discard(200L), w.nextStep(0))
        assertEquals(0.5f, w.catchUpFraction(100))
        assertTrue(w.nextStep(200) is FetchStep.Store)
    }

    @Test
    fun aFarForwardSeekSkipsInsteadOfStoringTheGap() {
        val w = window()
        w.request(0)
        w.fill(200)
        assertEquals(0L, w.request(5_000))
        // The stream is at 200; it reads on without storing until just before 5000.
        val step = w.nextStep(200)
        assertEquals(4_900L, w.frontier)
        assertEquals(4_900L, w.low)
        assertEquals(FetchStep.Discard(4_700L), step)
        assertTrue(w.nextStep(4_900) is FetchStep.Store)
    }

    @Test
    fun aNearForwardSeekJustWaitsForTheStream() {
        val w = window()
        w.request(0)
        w.fill(200)
        assertEquals(0L, w.request(700))
        assertTrue(w.nextStep(200) is FetchStep.Store)
        assertEquals(200L, w.frontier)
    }

    @Test
    fun aWindowAsBigAsTheFileKeepsEverythingAndNeverRestarts() {
        val w = SeekCacheWindow(total = 1_000L, capacity = 1_000L, backBytes = 0L)
        assertTrue(w.keepsEverything)
        w.request(0)
        repeat(10) { w.stored(100) }
        assertTrue(w.isComplete)
        assertEquals(FetchStep.Done, w.nextStep(1_000))
        assertEquals(500L, w.request(500))
        assertEquals(0L, w.low)
    }

    @Test
    fun aFullCacheDoesNotWaitForThePlayhead() {
        val w = SeekCacheWindow(total = 1_000_000L, capacity = 1_000_000L, backBytes = 0L)
        w.request(0)
        w.stored(500_000)
        assertTrue(w.nextStep(500_000) is FetchStep.Store)
        assertEquals(0L, w.request(900_000)) // ahead of the cache: waits, no skip
        assertTrue(w.nextStep(500_000) is FetchStep.Store)
    }

    @Test
    fun resetDropsEverything() {
        val w = window()
        w.fill(500)
        w.reset()
        assertEquals(0L, w.frontier)
        assertEquals(0L, w.availableAt(0))
    }
}

class SeekCacheViewTest {
    private val duration = 100_000L

    @Test
    fun aFullCacheCoversTheStartUpToTheFrontier() {
        val view = SeekCacheView(SeekCacheMode.Full, complete = false, cachedFraction = 0.4f)
        assertEquals(SeekCacheSpanMs(0L, 40_000L), view.cachedSpanMs(duration))
    }

    @Test
    fun aWindowCoversFromItsLowEdgeToItsFrontier() {
        val view = SeekCacheView(SeekCacheMode.Window(GB), complete = false, cachedFraction = 0.6f, lowFraction = 0.25f)
        assertEquals(SeekCacheSpanMs(25_000L, 60_000L), view.cachedSpanMs(duration))
    }

    @Test
    fun aCompleteCacheCoversTheWholeVideo() {
        val view = SeekCacheView(SeekCacheMode.Full, complete = true, cachedFraction = 1f)
        assertEquals(SeekCacheSpanMs(0L, duration), view.cachedSpanMs(duration))
    }

    @Test
    fun anUnknownDurationHasNoSpan() {
        assertNull(SeekCacheView(SeekCacheMode.Full, complete = false, cachedFraction = 0.4f).cachedSpanMs(0L))
    }
}

class SeekCacheBackBytesTest {
    @Test
    fun withoutADurationAQuarterOfTheWindowStaysBehind() {
        assertEquals(512L * MB, SeekCacheWindow.backBytesFor(2 * GB, 4 * GB, durationMs = null))
        assertEquals(500L * MB, SeekCacheWindow.defaultBackBytes(2_000L * MB))
    }

    @Test
    fun twoMinutesOfVideoWinWhenTheyAreMoreThanAQuarter() {
        // 3 GB over 3000 s is 1 MB/s: two minutes are 120 MB, more than a quarter of a 400 MB window (100 MB).
        assertEquals(120L * MB, SeekCacheWindow.backBytesFor(400 * MB, 3_000 * MB, durationMs = 3_000_000L))
    }

    @Test
    fun aQuarterWinsWhenTwoMinutesAreLess() {
        assertEquals(512L * MB, SeekCacheWindow.backBytesFor(2 * GB, 3_000 * MB, durationMs = 3_000_000L))
    }

    @Test
    fun halfTheWindowAtMostSoTheStreamKeepsRoomToReadAhead() {
        // 10 MB/s: two minutes are 1.2 GB, a window of 1 GB keeps half.
        assertEquals(512L * MB, SeekCacheWindow.backBytesFor(1 * GB, 30_000 * MB, durationMs = 3_000_000L))
    }

    @Test
    fun theWindowAppliesTheNewBackBytes() {
        val window = SeekCacheWindow(total = 10_000L, capacity = 1_000L)
        assertEquals(250L, window.backBytes)
        window.keepBack(400L)
        assertEquals(400L, window.backBytes)
    }
}

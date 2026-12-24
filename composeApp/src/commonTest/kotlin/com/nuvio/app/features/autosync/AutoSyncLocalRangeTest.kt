package com.nuvio.app.features.autosync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSyncLocalRangeTest {
    @Test
    fun noRangeReadsTheWholeFile() {
        val range = resolveAutoSyncLocalRange(null, 1_000L)
        assertEquals(200, range.status)
        assertEquals(0L, range.start)
        assertEquals(1_000L, range.length)
    }

    @Test
    fun closedRangeIsPartialContent() {
        val range = resolveAutoSyncLocalRange("bytes=100-199", 1_000L)
        assertEquals(206, range.status)
        assertEquals(100L, range.start)
        assertEquals(100L, range.length)
        assertEquals("bytes 100-199/1000", range.headers["content-range"])
    }

    @Test
    fun rangeEndIsClampedToTheFileSize() {
        val range = resolveAutoSyncLocalRange("bytes=900-5000", 1_000L)
        assertEquals(206, range.status)
        assertEquals(100L, range.length)
        assertEquals("bytes 900-999/1000", range.headers["content-range"])
    }

    @Test
    fun openEndedAndSuffixRanges() {
        assertEquals(500L, resolveAutoSyncLocalRange("bytes=500-", 1_000L).length)
        val suffix = resolveAutoSyncLocalRange("bytes=-200", 1_000L)
        assertEquals(800L, suffix.start)
        assertEquals(200L, suffix.length)
    }

    @Test
    fun startPastTheEndIsNotSatisfiable() {
        val range = resolveAutoSyncLocalRange("bytes=1000-1100", 1_000L)
        assertEquals(416, range.status)
        assertEquals(0L, range.length)
    }

    @Test
    fun localUrlDetection() {
        assertTrue(isAutoSyncLocalUrl("file:///data/Movie.mkv"))
        assertTrue(isAutoSyncLocalUrl("content://media/external/video/1"))
        assertTrue(isAutoSyncLocalUrl("/data/Movie.mkv"))
        assertFalse(isAutoSyncLocalUrl("https://example.com/Movie.mkv"))
        assertTrue(isAutoSyncReadableSourceUrl("http://example.com/Movie.mkv"))
        assertFalse(isAutoSyncReadableSourceUrl("rtmp://example.com/live"))
    }
}

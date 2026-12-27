package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneIndexRetryCapTest {
    private val day = IndexChunkRetryCap.WINDOW_MS

    @Test
    fun aRemoteIsCappedAfterThreeFailedChunksAndFreeAgainAfterADay() {
        var entries = emptyMap<String, IndexChunkRetryCap.Entry>()
        for (n in 1..2) {
            entries = IndexChunkRetryCap.recordFailure(entries, listOf("a"), nowMs = n * 1_000L)
            assertFalse(IndexChunkRetryCap.capped(entries, "a", n * 1_000L), "after $n failures")
        }
        entries = IndexChunkRetryCap.recordFailure(entries, listOf("a"), nowMs = 3_000L)
        assertTrue(IndexChunkRetryCap.capped(entries, "a", 3_000L))
        assertTrue(IndexChunkRetryCap.capped(entries, "a", 3_000L + day - 1))
        assertFalse(IndexChunkRetryCap.capped(entries, "a", 3_000L + day))
        assertFalse(IndexChunkRetryCap.capped(entries, "b", 3_000L), "another remote is not affected")
    }

    @Test
    fun aFailureAfterTheWindowStartsTheCountAgain() {
        var entries = emptyMap<String, IndexChunkRetryCap.Entry>()
        repeat(3) { entries = IndexChunkRetryCap.recordFailure(entries, listOf("a"), nowMs = 1_000L) }
        entries = IndexChunkRetryCap.recordFailure(entries, listOf("a"), nowMs = 1_000L + day)
        assertEquals(1, entries.getValue("a").count)
    }

    @Test
    fun indexNowClearsTheCapAndTheFileRoundTrips() {
        var entries = emptyMap<String, IndexChunkRetryCap.Entry>()
        repeat(3) { entries = IndexChunkRetryCap.recordFailure(entries, listOf("my remote", "b"), nowMs = 5L) }
        val back = IndexChunkRetryCap.parse(IndexChunkRetryCap.encode(entries))
        assertEquals(entries, back)
        val cleared = IndexChunkRetryCap.clear(back, listOf("my remote"))
        assertFalse(IndexChunkRetryCap.capped(cleared, "my remote", 6L))
        assertTrue(IndexChunkRetryCap.capped(cleared, "b", 6L))
        assertEquals(emptyMap(), IndexChunkRetryCap.parse("garbage\n1\tx\ty"))
    }
}

class RcloneTitlesAvailabilityTest {
    @Test
    fun theTitlesViewIsOfferedOnlyWhereAnIndexExists() {
        val runs = mapOf("a" to IndexRunState.Idle, "b" to IndexRunState.None)
        assertTrue(RcloneTitlesAvailability.offered(listOf("a"), runs))
        assertFalse(RcloneTitlesAvailability.offered(listOf("b"), runs))
        assertFalse(RcloneTitlesAvailability.offered(listOf("c"), runs), "a remote with no entry has no index")
        assertTrue(RcloneTitlesAvailability.offered(listOf("a", "b"), runs), "one indexed remote in scope is enough")
        assertTrue(RcloneTitlesAvailability.offered(listOf("a"), mapOf("a" to IndexRunState.Running)), "an unfinished index counts")
    }
}

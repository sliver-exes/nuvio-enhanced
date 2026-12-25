package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class MetadataRetryIdleTest {
    @Test
    fun waitsForIdleBeforeEveryAttempt() = runTest {
        val events = mutableListOf<String>()
        val result = fetchMetadataWithRetries<String>(
            attempts = 3,
            baseDelayMs = 10,
            awaitIdle = { events += "idle" },
        ) {
            events += "fetch"
            null
        }
        assertNull(result)
        assertEquals(listOf("idle", "fetch", "idle", "fetch", "idle", "fetch"), events)
    }

    @Test
    fun stopsAtFirstHit() = runTest {
        var fetches = 0
        val result = fetchMetadataWithRetries(
            attempts = 3,
            baseDelayMs = 10,
            awaitIdle = {},
        ) {
            fetches++
            if (fetches == 2) "meta" else null
        }
        assertEquals("meta", result)
        assertEquals(2, fetches)
    }
}

package com.nuvio.app.features.trakt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TraktPendingSyncTest {
    @Test
    fun `stop outcome retries rate limits and server errors only`() {
        assertEquals(TraktStopOutcome.DELIVERED, traktStopOutcome(201))
        assertEquals(TraktStopOutcome.DELIVERED, traktStopOutcome(409))
        assertEquals(TraktStopOutcome.RETRY_LATER, traktStopOutcome(429))
        assertEquals(TraktStopOutcome.RETRY_LATER, traktStopOutcome(503))
        assertEquals(TraktStopOutcome.DROP, traktStopOutcome(404))
        assertEquals(TraktStopOutcome.DROP, traktStopOutcome(422))
    }

    @Test
    fun `newest queued stop per title wins and the queue is capped`() {
        var state = TraktPendingSyncState()
        state = state.withStop(stop("movie:a", "old", 1L)).withStop(stop("movie:a", "new", 2L))
        assertEquals(listOf("new"), state.stops.map { it.body })

        (1..TRAKT_PENDING_MAX_STOPS + 5).forEach { state = state.withStop(stop("movie:$it", "b$it", 10L + it)) }
        assertEquals(TRAKT_PENDING_MAX_STOPS, state.stops.size)
        assertEquals("b${TRAKT_PENDING_MAX_STOPS + 5}", state.stops.last().body)
    }

    @Test
    fun `queue survives encode and decode and drops expired entries`() {
        val state = TraktPendingSyncState()
            .withStop(stop("movie:a", "a", 0L))
            .withRemoval(TraktPendingRemoval("tt1", 1, 2, createdAtMs = 0L))
            .withStop(stop("movie:b", "b", TRAKT_PENDING_MAX_AGE_MS))

        val decoded = decodeTraktPendingSync(encodeTraktPendingSync(state))
        assertEquals(state, decoded)

        val pruned = decoded.pruned(TRAKT_PENDING_MAX_AGE_MS + 1L)
        assertEquals(listOf("b"), pruned.stops.map { it.body })
        assertTrue(pruned.removals.isEmpty())
        assertEquals(TraktPendingSyncState(), decodeTraktPendingSync("not json"))
        assertEquals(TraktPendingSyncState(), decodeTraktPendingSync(null))
    }

    @Test
    fun `removal is queued once per episode and cleared when done`() {
        val removal = TraktPendingRemoval("tt1", 1, 2, createdAtMs = 5L)
        val state = TraktPendingSyncState().withRemoval(removal).withRemoval(removal.copy(createdAtMs = 6L))
        assertEquals(1, state.removals.size)
        assertEquals(6L, state.removals.single().createdAtMs)
        assertTrue(state.withoutRemoval(state.removals.single()).isEmpty)
    }

    // The removal tombstone tests were dropped with the fork tombstone (OVL-4 DROP T2): upstream's
    // TraktTrackingProgressProvider.applyOptimisticRemoval/isRemoved (3 min TTL, show-wide key) does the same, and
    // TraktSimTest.removed_continue_watching_card_stays_gone_while_a_stale_refresh_lands proves it end to end.

    private fun stop(itemKey: String, body: String, createdAtMs: Long) =
        TraktPendingStop(profileId = 1, itemKey = itemKey, body = body, createdAtMs = createdAtMs)
}

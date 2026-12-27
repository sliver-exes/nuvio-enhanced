package com.nuvio.app.features.trakt

import com.nuvio.app.features.watchprogress.WatchProgressEntry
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

    @Test
    fun `tombstone hides a removed card from a stale refresh until it expires`() {
        val removed = entry("show", 1, 2)
        val other = entry("show", 1, 3)
        val stale = listOf(removed, other)
        val tombstone = TraktRemovalTombstone(contentId = "show", seasonNumber = 1, episodeNumber = 2, expiresAtMs = 1_000L)

        assertEquals(listOf(other), stale.withoutTraktRemovalTombstones(listOf(tombstone), nowMs = 500L))
        assertEquals(stale, stale.withoutTraktRemovalTombstones(listOf(tombstone), nowMs = 1_000L))
        assertEquals(stale, stale.withoutTraktRemovalTombstones(emptyList(), nowMs = 0L))
    }

    @Test
    fun `show wide and video id tombstones match`() {
        val a = entry("show", 1, 2)
        val b = entry("other", 1, 2)
        val showWide = TraktRemovalTombstone(contentId = "show", expiresAtMs = 10L)
        assertEquals(listOf(b), listOf(a, b).withoutTraktRemovalTombstones(listOf(showWide), 0L))
        val byVideo = TraktRemovalTombstone(videoId = b.videoId, expiresAtMs = 10L)
        assertEquals(listOf(a), listOf(a, b).withoutTraktRemovalTombstones(listOf(byVideo), 0L))
    }

    private fun stop(itemKey: String, body: String, createdAtMs: Long) =
        TraktPendingStop(profileId = 1, itemKey = itemKey, body = body, createdAtMs = createdAtMs)

    private fun entry(contentId: String, season: Int, episode: Int) = WatchProgressEntry(
        contentType = "series",
        parentMetaId = contentId,
        parentMetaType = "series",
        videoId = "$contentId:$season:$episode",
        title = "Show",
        seasonNumber = season,
        episodeNumber = episode,
        lastPositionMs = 100L,
        durationMs = 1_000L,
        lastUpdatedEpochMs = 10L,
    )
}

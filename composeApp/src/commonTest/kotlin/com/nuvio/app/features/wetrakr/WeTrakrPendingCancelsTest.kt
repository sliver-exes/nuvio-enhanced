package com.nuvio.app.features.wetrakr

import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class WeTrakrPendingCancelsTest {
    private val playback = WeTrakrPlayback(
        type = "episode",
        media = WeTrakrMedia(id = 7L, type = "show", ids = WeTrakrIds(imdb = "tt1234567")),
        season = 1,
        number = 2,
    )
    private val entry = WatchProgressEntry(
        contentType = "series",
        parentMetaId = "tt1234567",
        parentMetaType = "series",
        videoId = "tt1234567:1:2",
        title = "Show",
        seasonNumber = 1,
        episodeNumber = 2,
        lastPositionMs = 100L,
        durationMs = 1_000L,
        lastUpdatedEpochMs = 10L,
    )

    @Test
    fun `removal moves the playback row to the pending queue`() {
        val snapshot = WeTrakrSyncSnapshot(userId = 1L, playback = listOf(playback))
        val queued = snapshot.withQueuedCancels(listOf(entry), emptyMap())

        assertEquals(emptyList(), queued.playback)
        assertEquals(listOf(playback), queued.pendingCancels)
    }

    @Test
    fun `a second removal after the row is gone keeps the queued cancel`() {
        val snapshot = WeTrakrSyncSnapshot(userId = 1L, playback = listOf(playback))
        val once = snapshot.withQueuedCancels(listOf(entry), emptyMap())
        val twice = once.withQueuedCancels(listOf(entry), emptyMap())

        assertEquals(listOf(playback), twice.pendingCancels)
        assertNotNull(twice.pendingCancels.firstOrNull())
    }

    @Test
    fun `refresh does not bring back a row whose cancel is pending`() {
        val refreshed = listOf(playback.copy(progressPercent = 55.0))
        assertEquals(emptyList(), refreshed.withoutPending(listOf(playback)))
        assertEquals(refreshed, refreshed.withoutPending(emptyList()))
    }
}

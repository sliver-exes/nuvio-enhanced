package com.nuvio.app.features.watched

import com.nuvio.app.features.tracking.TrackingProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PendingProviderDeletesTest {
    private val item = WatchedItem(id = "tt1234567", type = "movie", name = "Movie", markedAtEpochMs = 10L)
    private val key = watchedItemKey(item.type, item.id, item.season, item.episode)

    @Test
    fun `a failed tracker delete is queued per provider and masks the snapshot`() {
        val queue = PendingProviderDeletes()
        queue.add(TrackingProviderId.TRAKT, listOf(item))

        assertEquals(setOf(key), queue.keys(TrackingProviderId.TRAKT))
        assertTrue(queue.keys(TrackingProviderId.SIMKL).isEmpty())
        val merged = mergeWatchedSnapshot(
            serverItems = listOf(item),
            localItems = emptyList(),
            dirtyKeys = emptySet(),
            acknowledgeDirtyByPresence = true,
            pendingDeleteKeys = queue.keys(TrackingProviderId.TRAKT),
        )
        assertTrue(merged.items.isEmpty())
    }

    @Test
    fun `a delivered delete leaves the queue and a re-mark drops it`() {
        val queue = PendingProviderDeletes()
        queue.add(TrackingProviderId.TRAKT, listOf(item))
        queue.remove(TrackingProviderId.TRAKT, listOf(item))
        assertTrue(queue.providerIds().isEmpty())

        queue.add(TrackingProviderId.TRAKT, listOf(item))
        assertTrue(queue.dropPresent(TrackingProviderId.TRAKT, setOf(key)))
        assertTrue(queue.items(TrackingProviderId.TRAKT).isEmpty())
    }
}

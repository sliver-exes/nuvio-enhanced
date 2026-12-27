package com.nuvio.app.features.watched

import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.watching.sync.trimToNewest

/**
 * Un-marks whose delete has not reached a tracker (Trakt, Simkl, ...) yet, per provider.
 * Not thread-safe: the owner guards it with its own lock.
 */
internal class PendingProviderDeletes {
    private val byProvider = mutableMapOf<TrackingProviderId, LinkedHashMap<String, WatchedItem>>()

    fun add(providerId: TrackingProviderId, items: Collection<WatchedItem>) {
        val queue = byProvider.getOrPut(providerId) { linkedMapOf() }
        items.forEach { item -> queue[item.pendingKey()] = item }
        queue.trimToNewest()
    }

    fun remove(providerId: TrackingProviderId, items: Collection<WatchedItem>) {
        val queue = byProvider[providerId] ?: return
        items.forEach { item -> queue.remove(item.pendingKey()) }
        if (queue.isEmpty()) byProvider.remove(providerId)
    }

    fun keys(providerId: TrackingProviderId): Set<String> = byProvider[providerId]?.keys?.toSet().orEmpty()

    fun items(providerId: TrackingProviderId): List<WatchedItem> = byProvider[providerId]?.values?.toList().orEmpty()

    fun providerIds(): Set<TrackingProviderId> = byProvider.keys.toSet()

    /** A mark made after the un-mark wins, so its delete is dropped. Returns true if anything was dropped. */
    fun dropPresent(providerId: TrackingProviderId, presentKeys: Set<String>): Boolean {
        val queue = byProvider[providerId] ?: return false
        val dropped = queue.keys.removeAll { key -> key in presentKeys }
        if (queue.isEmpty()) byProvider.remove(providerId)
        return dropped
    }

    fun clear() = byProvider.clear()

    private fun WatchedItem.pendingKey(): String = watchedItemKey(type, id, season, episode)
}

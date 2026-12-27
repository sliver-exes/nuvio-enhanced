package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta

/**
 * Background metadata for cloud cards, the same two stages the title page uses, never blocking browsing.
 * Stage 0 is the card itself (parsed name, [RcloneArt.cached]); this object is stage 1: [RcloneArt.lookup] for the
 * anchor file, then [com.nuvio.app.features.details.MetaDetailsRepository.fetchLightweight] by IMDb id, merged into
 * [RcloneMetaStore]. Results appear in [RcloneMetaStore.all]. At most [CONCURRENCY] cards are in flight, one request per
 * distinct title (the art cache is keyed by title, not by file), and a throttled provider backs off.
 */
internal object RcloneCloudMeta {
    const val CONCURRENCY = 2

    /**
     * Asks for the metadata of [card] (a visible card, or one of the first few of the grid). Returns at once: queued,
     * deduplicated by [CloudCard.id], skipped when [RcloneMetaStore] has a fresh record or the card is a Folder.
     */
    fun request(card: CloudCard) {
        TODO("step 2")
    }

    /** The card left the screen: drops it from the queue if it has not started. */
    fun cancel(cardId: String) {
        TODO("step 2")
    }

    /** One card, now, suspending (for tests and for a title opened from the grid). Null when nothing matched. */
    suspend fun enrich(card: CloudCard): StoredOfflineMeta? {
        TODO("step 2")
    }
}

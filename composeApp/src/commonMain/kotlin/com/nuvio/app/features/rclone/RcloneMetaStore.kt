package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import kotlinx.coroutines.flow.StateFlow

/**
 * Enriched metadata per [CloudCard.id], the same [StoredOfflineMeta] a Downloaded title uses. Kept in
 * [RcloneDiskCache] under "rclone/cloudmeta.json" (size-capped like the art cache); a record older than [TTL_MS]
 * is fetched again.
 */
internal object RcloneMetaStore {
    const val TTL_MS = 30L * 24 * 60 * 60 * 1000

    /** Everything known now; the grid maps cards to this and recomposes as it grows. */
    val all: StateFlow<Map<String, StoredOfflineMeta>>
        get() = TODO("step 2")

    operator fun get(cardId: String): StoredOfflineMeta? {
        TODO("step 2")
    }

    fun put(cardId: String, meta: StoredOfflineMeta) {
        TODO("step 2")
    }
}

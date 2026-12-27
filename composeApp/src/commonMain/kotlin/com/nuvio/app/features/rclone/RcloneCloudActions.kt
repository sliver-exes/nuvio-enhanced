package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta

/** What a bulk watched change did: [count] items written, [truncated] when the card has more than the cap of episodes. */
internal class CloudMarkResult(val count: Int, val truncated: Boolean)

/**
 * The actions of the long-press menu and of multi-select, shared by Library > Cloud (Part B) and the folder browser
 * (Part C). Everything writes into the existing stores: [com.nuvio.app.features.library.LibraryRepository] and
 * [com.nuvio.app.features.watched.WatchedRepository]. Nothing here touches rclone.
 */
internal object RcloneCloudActions {
    /** True when the card is saved in the library (by [CloudCard.id] and type). */
    fun isInLibrary(card: CloudCard): Boolean {
        TODO("step 2")
    }

    /** Saves [card] ([toLibraryItem] with [meta]) in the library. */
    fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta? = null) {
        TODO("step 2")
    }

    fun removeFromLibrary(card: CloudCard) {
        TODO("step 2")
    }

    /**
     * Movie: one WatchedItem (type movie, id [CloudCard.id], videoId [RclonePaths.videoId]). Series: one per episode (type
     * series, id [CloudCard.id], season, episode, videoId "<id>:<s>:<e>"), at most [RcloneCloudLibrary.EPISODE_CAP].
     * Folder: no-op, count 0.
     */
    fun markWatched(card: CloudCard): CloudMarkResult {
        TODO("step 2")
    }

    fun markUnwatched(card: CloudCard): CloudMarkResult {
        TODO("step 2")
    }

    /**
     * Watched badge of a grid card. Movie: [RcloneWatch.resolve] on the file. Series: every episode of the card is
     * watched (by the card's episode keys, or by [RcloneWatch.resolve] on its file); a card with no episodes is not.
     * Folder: false. Pure; [entries] and [watchedKeys] are the stores' current values (see [rememberCloudWatchLookup]).
     */
    fun isWatched(
        card: CloudCard,
        entries: Collection<com.nuvio.app.features.watchprogress.WatchProgressEntry>,
        watchedKeys: Set<String>,
    ): Boolean {
        TODO("step 2")
    }
}

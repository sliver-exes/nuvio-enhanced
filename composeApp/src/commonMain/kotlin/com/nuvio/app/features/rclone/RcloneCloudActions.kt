package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watchprogress.WatchProgressEntry

/** What a bulk watched change did: [count] items written, [truncated] when the card has more than the cap of episodes. */
internal class CloudMarkResult(val count: Int, val truncated: Boolean)

/**
 * The actions of the long-press menu and of multi-select, shared by Library > Cloud (Part B) and the folder browser
 * (Part C). Everything writes into the existing stores: [com.nuvio.app.features.library.LibraryRepository] and
 * [com.nuvio.app.features.watched.WatchedRepository]. Nothing here touches rclone.
 */
internal object RcloneCloudActions {
    /** True when the card is saved in the library (by [CloudCard.id] and type). */
    fun isInLibrary(card: CloudCard): Boolean = LibraryRepository.isSaved(card.id, card.kind.libraryType)

    /** Saves [card] ([toLibraryItem] with [meta]) in the library. Cloud ids stay on this device (see isLocalOnlyLibraryId). */
    fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta? = null) {
        LibraryRepository.save(card.toLibraryItem(meta))
    }

    fun removeFromLibrary(card: CloudCard) {
        LibraryRepository.remove(card.id)
    }

    /**
     * The watched items a mark writes. Movie: one (type movie, id [CloudCard.id], videoId [RclonePaths.videoId]). Series:
     * one per episode (type series, id [CloudCard.id], season, episode, videoId "<id>:<s>:<e>"), at most
     * [RcloneCloudLibrary.EPISODE_CAP]. Folder: none. Pure.
     */
    fun watchedItems(card: CloudCard): List<WatchedItem> = when (card.kind) {
        CloudCardKind.Movie -> listOf(
            WatchedItem(
                id = card.id,
                type = "movie",
                name = card.title,
                releaseInfo = card.year?.toString(),
                videoId = RclonePaths.videoId(card.remote, card.path),
                markedAtEpochMs = 0L,
            ),
        )
        CloudCardKind.Series -> card.episodes.take(RcloneCloudLibrary.EPISODE_CAP).map { episode ->
            WatchedItem(
                id = card.id,
                type = "series",
                name = card.title,
                releaseInfo = card.year?.toString(),
                season = episode.season,
                episode = episode.episode,
                videoId = "${card.id}:${episode.season}:${episode.episode}",
                markedAtEpochMs = 0L,
            )
        }
        CloudCardKind.Folder -> emptyList()
    }

    /** Marks the card watched (Movie: the file, Series: every episode, capped; Folder: nothing). */
    fun markWatched(card: CloudCard): CloudMarkResult {
        val items = watchedItems(card)
        if (items.isNotEmpty()) WatchedRepository.markWatched(items)
        return CloudMarkResult(items.size, card.episodesTruncated)
    }

    fun markUnwatched(card: CloudCard): CloudMarkResult {
        val items = watchedItems(card)
        if (items.isNotEmpty()) WatchedRepository.unmarkWatched(items)
        return CloudMarkResult(items.size, card.episodesTruncated)
    }

    /**
     * Watched badge of a grid card. Movie: [RcloneWatch.resolve] on the file. Series: every episode of the card is
     * watched (by the card's episode keys, or by [RcloneWatch.resolve] on its file); a card with no episodes is not.
     * Folder: false. Pure; [entries] and [watchedKeys] are the stores' current values (see [rememberCloudWatchLookup]).
     */
    fun isWatched(
        card: CloudCard,
        entries: Collection<WatchProgressEntry>,
        watchedKeys: Set<String>,
        index: WatchEntryIndex? = null,
    ): Boolean = when (card.kind) {
        CloudCardKind.Movie ->
            watchedItemKeys(type = "movie", id = card.id).any(watchedKeys::contains) ||
                RcloneWatch.resolve(card.remote, card.path, entries, watchedKeys, index).watched
        CloudCardKind.Series ->
            card.episodes.isNotEmpty() && card.episodes.all { episode ->
                watchedItemKeys(type = "series", id = card.id, season = episode.season, episode = episode.episode).any(watchedKeys::contains) ||
                    RcloneWatch.resolve(episode.remote, episode.path, entries, watchedKeys, index).watched
            }
        CloudCardKind.Folder -> false
    }
}

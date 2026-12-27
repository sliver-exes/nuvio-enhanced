package com.nuvio.app.features.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.rclone.CloudCard
import com.nuvio.app.features.rclone.RcloneCloudMeta
import com.nuvio.app.features.rclone.toLibraryItem
import com.nuvio.app.features.watched.watchedItemKeys

/*
 * Discover > Cloud: the poster grid of the cloud. Cards come from RcloneCloudLibrary (Part A), become LibraryItems with
 * their enriched metadata, and go through the same projection, controls and poster grid as Library > Downloaded. The
 * functions here are pure where they can be, so the host tests cover section building, every filter, the eye badge and
 * the metadata feed without a screen.
 */

private val CloudSectionOrder = listOf("movie", "series", "folder")

/** One section per card kind (movies, series, folders), newest first, the way Downloaded groups its titles. */
internal fun buildCloudSections(
    cards: List<CloudCard>,
    metaFor: (cardId: String) -> StoredOfflineMeta?,
): List<LibrarySection> =
    cards
        .map { card -> card.toLibraryItem(metaFor(card.id)) }
        .distinctBy { item -> item.id }
        .groupBy { item -> item.type }
        .entries
        .sortedBy { (type, _) -> CloudSectionOrder.indexOf(type).takeIf { it >= 0 } ?: CloudSectionOrder.size }
        .map { (type, items) ->
            LibrarySection(
                type = type,
                displayTitle = type.toLibraryDisplayTitle(),
                items = items.sortedByDescending { item -> item.savedAtEpochMs },
            )
        }

/**
 * The watched keys the poster grid reads: the store's keys plus the key of every card that [watchedOf] says is watched
 * (a movie by its file, a series when every known episode is). The grid draws the eye badge from this set, so the badge
 * and the Watched filter agree. A Folder card is never watched.
 */
internal fun cloudWatchedKeys(
    cards: List<CloudCard>,
    watchedKeys: Set<String>,
    watchedOf: (CloudCard) -> Boolean,
): Set<String> {
    val extra = cards
        .filter { card -> card.supportsWatched && watchedOf(card) }
        .flatMapTo(linkedSetOf<String>()) { card -> watchedItemKeys(type = card.kind.libraryType, id = card.id) }
    return if (extra.isEmpty()) watchedKeys else watchedKeys + extra
}

/**
 * The line under a cloud poster: the year when known (with the episode count of a series), else the episode count of a
 * series, else "N videos"; blank when none is known. Never "Unknown". [episodes] and [videos] are the localised texts.
 */
internal fun cloudCardLine(year: String?, episodes: String?, videos: String?, fileInfo: String? = null): String {
    val y = year?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        y != null && episodes != null -> "$y · $episodes"
        y != null -> y
        episodes != null -> episodes
        // A file with no year: what its name and size say ("1080p · 2.1 GB").
        fileInfo != null -> fileInfo
        videos != null -> videos
        else -> ""
    }
}

/** The detail line of a cloud card: the release info, then the episode count of a series ("2019 · 24 episodes"); the count alone when there is no year. */
internal fun cloudReleaseLine(base: String, hasYear: Boolean, episodes: String?): String = when {
    episodes == null -> base
    hasYear -> "$base · $episodes"
    else -> episodes
}

/** The projection of the Cloud grid: Downloaded's own function, local-source rules (default sort = Recently Added). */
internal fun buildCloudProjection(
    sections: List<LibrarySection>,
    selectedType: String?,
    sortOption: LibrarySortOption,
    selectedGenre: String?,
    selectedYear: String?,
    watchedFilter: LibraryWatchedFilter,
    isWatched: (LibraryItem) -> Boolean,
): LibraryVerticalProjection =
    buildLibraryVerticalProjection(
        sections = sections,
        sourceMode = LibrarySourceMode.LOCAL,
        selectedSectionKey = null,
        selectedType = selectedType,
        sortOption = effectiveLibrarySortOption(sortOption, LibrarySourceMode.LOCAL),
        selectedGenre = selectedGenre,
        selectedYear = selectedYear,
        watchedFilter = watchedFilter,
        isWatched = isWatched,
    )

/** Builds each card's [LibraryItem] once and again only when the card or its metadata changed. */
internal class CloudItemCache {
    private class Entry(val card: CloudCard, val meta: StoredOfflineMeta?, val item: LibraryItem)

    private val entries = HashMap<String, Entry>()

    /** How many items were built (not served from the cache) so far; for tests. */
    var built: Int = 0
        private set

    fun item(card: CloudCard, meta: StoredOfflineMeta?): LibraryItem {
        val kept = entries[card.id]
        if (kept != null && kept.card === card && kept.meta == meta) return kept.item
        built++
        return card.toLibraryItem(meta).also { entries[card.id] = Entry(card, meta, it) }
    }
}

/** [buildCloudSections] over a per-card item function (see [CloudItemCache]). */
internal fun buildCloudSectionsOf(cards: List<CloudCard>, itemFor: (CloudCard) -> LibraryItem): List<LibrarySection> =
    cards
        .map(itemFor)
        .distinctBy { item -> item.id }
        .groupBy { item -> item.type }
        .entries
        .sortedBy { (type, _) -> CloudSectionOrder.indexOf(type).takeIf { it >= 0 } ?: CloudSectionOrder.size }
        .map { (type, items) ->
            LibrarySection(
                type = type,
                displayTitle = type.toLibraryDisplayTitle(),
                items = items.sortedByDescending { item -> item.savedAtEpochMs },
            )
        }

/** The part of the metadata store that belongs to [cards]: equal while only other cards' metadata arrives. */
internal fun cloudRelevantMeta(cards: List<CloudCard>, meta: Map<String, StoredOfflineMeta>): Map<String, StoredOfflineMeta> {
    if (meta.isEmpty()) return emptyMap()
    val out = HashMap<String, StoredOfflineMeta>()
    for (card in cards) meta[card.id]?.let { out[card.id] = it }
    return out
}

/**
 * The rows of the grid keyed once, so that finding the cards on screen costs a few lookups per scroll frame instead
 * of re-chunking every entry and building a key string per row.
 */
internal class CloudRowIndex(private val entries: List<Pair<String, String>>, private val columns: Int) {
    private val rowOfKey = HashMap<Any, Int>()
    private val rowCount: Int

    init {
        if (entries.isEmpty() || columns <= 0) {
            rowCount = 0
        } else {
            rowCount = (entries.size + columns - 1) / columns
            for (row in 0 until rowCount) {
                val (type, id) = entries[row * columns]
                rowOfKey[cloudRowKey(type, id)] = row
            }
        }
    }

    /** Same answer as [cloudVisibleCardIds]. */
    fun visibleCardIds(visibleKeys: Collection<Any?>, lookahead: Int = 1): List<String> {
        if (rowCount == 0) return emptyList()
        var first = Int.MAX_VALUE
        var last = -1
        for (key in visibleKeys) {
            val row = rowOfKey[key ?: continue] ?: continue
            if (row < first) first = row
            if (row > last) last = row
        }
        if (last < 0) return emptyList()
        val from = (first - lookahead).coerceAtLeast(0)
        val to = (last + lookahead).coerceAtMost(rowCount - 1)
        val ids = ArrayList<String>((to - from + 1) * columns)
        for (index in from * columns until minOf(entries.size, (to + 1) * columns)) ids += entries[index].second
        return ids
    }
}

/** The lazy-list key [libraryVerticalContent] gives the row that starts with this entry. */
internal fun cloudRowKey(type: String, id: String): String = "library-vertical:$type:$id"

/**
 * Ids of the cards in the rows on screen plus [lookahead] rows each side. [entries] is the grid's order as
 * (type, id), [visibleKeys] the keys of the lazy list's visible items. Rows are [columns] wide.
 */
internal fun cloudVisibleCardIds(
    entries: List<Pair<String, String>>,
    columns: Int,
    visibleKeys: Collection<Any?>,
    lookahead: Int = 1,
): List<String> {
    return CloudRowIndex(entries, columns).visibleCardIds(visibleKeys, lookahead)
}

/**
 * Stage 1 of the metadata: asks [RcloneCloudMeta] for the cards on screen (and one row either side), and drops the ones
 * that scrolled away before they started. Renders nothing.
 */
@Composable
internal fun CloudMetaFeeder(
    listState: LazyListState,
    entries: List<Pair<String, String>>,
    columns: Int,
    cardsById: Map<String, CloudCard>,
) {
    val cards by rememberUpdatedState(cardsById)
    LaunchedEffect(entries, columns) {
        var requested = emptySet<String>()
        val rowIndex = CloudRowIndex(entries, columns)
        try {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { info -> info.key } }.collect { keys ->
                val ids = rowIndex.visibleCardIds(keys).toSet()
                (requested - ids).forEach { id -> RcloneCloudMeta.cancel(id) }
                (ids - requested).forEach { id -> cards[id]?.let { card -> RcloneCloudMeta.request(card) } }
                requested = ids
            }
        } finally {
            requested.forEach { id -> RcloneCloudMeta.cancel(id) }
        }
    }
}

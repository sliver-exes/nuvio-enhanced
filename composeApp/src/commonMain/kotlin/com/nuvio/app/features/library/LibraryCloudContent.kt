package com.nuvio.app.features.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.ScreenActivityEffect
import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.rclone.CloudCard
import com.nuvio.app.features.rclone.CloudSearchScope
import com.nuvio.app.features.rclone.RcloneCloudLibrary
import com.nuvio.app.features.rclone.RcloneCloudMeta
import com.nuvio.app.features.rclone.RcloneCloudSearch
import com.nuvio.app.features.rclone.RcloneIndexing
import com.nuvio.app.features.rclone.RcloneLibrary
import com.nuvio.app.features.rclone.toLibraryItem
import com.nuvio.app.features.watched.watchedItemKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/*
 * Library > Cloud: the grid of the indexed cloud. Cards come from RcloneCloudLibrary (Part A), become LibraryItems with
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
    if (entries.isEmpty() || columns <= 0) return emptyList()
    val rows = entries.chunked(columns)
    val visibleRows = rows.indices.filter { index ->
        val (type, id) = rows[index].first()
        cloudRowKey(type, id) in visibleKeys
    }
    if (visibleRows.isEmpty()) return emptyList()
    val from = (visibleRows.first() - lookahead).coerceAtLeast(0)
    val to = (visibleRows.last() + lookahead).coerceAtMost(rows.lastIndex)
    return (from..to).flatMap { index -> rows[index].map { (_, id) -> id } }
}

/** The cards of the cloud (index only), reloaded when the ON remotes change or an index run ends. Null until the first load. */
@Composable
internal fun rememberCloudCards(enabled: Boolean): List<CloudCard>? {
    val remotes by remember(enabled) {
        if (enabled) RcloneLibrary.activeRemotes else MutableStateFlow(emptyList<String>())
    }.collectAsStateWithLifecycle()
    // Only the finish times: the running index state ticks with every file counted and must not recompose the screen.
    val finished by remember(enabled) {
        if (enabled) {
            RcloneIndexing.state
                .map { state -> state.status.map { (remote, status) -> remote to status.lastFinishMs } }
                .distinctUntilChanged()
        } else {
            flowOf(emptyList<Pair<String, Long>>())
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList<Pair<String, Long>>())
    var cards by remember { mutableStateOf<List<CloudCard>?>(null) }
    ScreenActivityEffect(enabled, remotes, finished) { active ->
        if (!active || !enabled) return@ScreenActivityEffect
        cards = try {
            withContext(Dispatchers.Default) { RcloneCloudLibrary.load(remotes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    return cards
}

/** The cloud-only search of the Cloud root: debounced, never the addon search. Null = no search active (show every card). */
@Composable
internal fun rememberCloudSearchCards(enabled: Boolean, query: String): List<CloudCard>? {
    val remotes by RcloneLibrary.activeRemotes.collectAsStateWithLifecycle()
    var result by remember { mutableStateOf<List<CloudCard>?>(null) }
    LaunchedEffect(enabled, query, remotes) {
        if (!enabled || !RcloneCloudSearch.isRunnable(query)) {
            result = null
            return@LaunchedEffect
        }
        delay(RcloneCloudSearch.DEBOUNCE_MS)
        result = try {
            RcloneCloudSearch.run(CloudSearchScope(remote = null, folder = ""), query.trim()).cards
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    return result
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
        try {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { info -> info.key } }.collect { keys ->
                val ids = cloudVisibleCardIds(entries, columns, keys).toSet()
                (requested - ids).forEach { id -> RcloneCloudMeta.cancel(id) }
                (ids - requested).forEach { id -> cards[id]?.let { card -> RcloneCloudMeta.request(card) } }
                requested = ids
            }
        } finally {
            requested.forEach { id -> RcloneCloudMeta.cancel(id) }
        }
    }
}

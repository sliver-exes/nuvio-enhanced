package com.nuvio.app.features.rclone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.background.appBackgroundCover
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.CloudMetaFeeder
import com.nuvio.app.features.library.LibraryDisplaySettingsRepository
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryLayoutMode
import com.nuvio.app.features.library.LibrarySavedControls
import com.nuvio.app.features.library.LibrarySection
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.library.LibraryVerticalProjection
import com.nuvio.app.features.library.LibraryWatchedFilter
import com.nuvio.app.features.library.buildCloudProjection
import com.nuvio.app.features.library.buildCloudSections
import com.nuvio.app.features.library.cloudCardLine
import com.nuvio.app.features.library.cloudVisibleCardIds
import com.nuvio.app.features.library.cloudWatchedKeys
import com.nuvio.app.features.library.effectiveLibrarySortOption
import com.nuvio.app.features.library.libraryContentTransitionModifier
import com.nuvio.app.features.library.libraryVerticalContent
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watching.application.WatchingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.rclone_video_count
import org.jetbrains.compose.resources.getPluralString

/*
 * Discover > Cloud as a poster grid: the folders, films and series of the open folder as the same cards, controls, eye
 * badge and long-press menu as Library > Downloaded. The cards are built here from the folder view ([DiscoverGridCards],
 * pure), the rest is Downloaded's own pieces (buildCloudSections/Projection, LibrarySavedControls, libraryVerticalContent).
 */

/** The cards of one open folder, and which of them are files (id to the index row). */
internal class DiscoverGridCards(val cards: List<CloudCard>, val files: Map<String, IndexHit>) {
    /** The key the selection set holds for [card] (see [CloudSelect]). */
    fun selectKey(card: CloudCard): String =
        files[card.id]?.let(CloudSelect::fileKey) ?: CloudSelect.folderKey(card.remote, card.path)

    companion object {
        /**
         * Folders first (a series folder as its Series card once resolved), then the videos (archives are not titles).
         * Pure: [folderCards] is [RcloneDiscoverState.folderCards].
         */
        fun build(remote: String, folder: String, view: CloudFolderView, folderCards: Map<String, CloudCard>): DiscoverGridCards {
            val cards = ArrayList<CloudCard>(view.folders.size + view.videos.size)
            val files = LinkedHashMap<String, IndexHit>()
            for (name in view.folders) {
                val path = RclonePaths.join(folder, name)
                cards += folderCards[CloudCards.key(remote, path)] ?: CloudCards.plainFolder(remote, path)
            }
            for (hit in view.videos) {
                if (RcloneArchiveRows.isArchive(hit.name)) continue
                val card = RcloneCloudLibrary.cardForFile(hit)
                if (card.id in files) continue
                files[card.id] = hit
                cards += card
            }
            return DiscoverGridCards(cards, files)
        }
    }
}

/**
 * The poster grid draws the open folder only: not the list of remotes (no folder open yet; those stay rows in either
 * layout), not a search, not the Titles view, and not the List layout.
 */
internal fun cloudGridActive(state: RcloneDiscoverState): Boolean =
    RcloneDiscover.resolve(state.scope, state.path) != null && state.prefs.gridView && !state.searching && !state.titlesMode

/** What the grid rows of [cloudPosterGrid] need; built by [rememberCloudGridModel] from the screen's state. */
internal class CloudGridModel(
    val projection: LibraryVerticalProjection,
    val sortOption: LibrarySortOption,
    val watchedFilter: LibraryWatchedFilter,
    val columns: Int,
    val releaseInfoFor: (LibraryItem) -> String,
    val watchedKeys: Set<String>,
    val fullyWatchedSeriesKeys: Set<String>,
    val selectedIds: Set<String>,
    val onGenre: (String?) -> Unit,
    val onYear: (String?) -> Unit,
    val onWatched: (LibraryWatchedFilter) -> Unit,
    val onClick: (LibraryItem) -> Unit,
    val onLongClick: (LibraryItem, LibrarySection) -> Unit,
)

/**
 * The model of the poster grid for the open folder of Discover > Cloud, or null when the screen shows no poster grid
 * (the list of remotes, a search, the Titles view, the List layout). Also hosts what runs beside the grid: the metadata
 * feed of the cards on screen, the folder resolver of the folders on screen, and the long-press menu.
 */
@Composable
internal fun rememberCloudGridModel(
    state: RcloneDiscoverState,
    columns: Int,
    listState: LazyListState,
    actions: RcloneDiscoverActions,
): CloudGridModel? {
    val here = RcloneDiscover.resolve(state.scope, state.path)
    val active = cloudGridActive(state)
    val displaySettings by remember {
        LibraryDisplaySettingsRepository.ensureLoaded()
        LibraryDisplaySettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watched by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val metaFlow = remember(active) { if (active) RcloneMetaStore.all else MutableStateFlow(emptyMap<String, StoredOfflineMeta>()) }
    val meta by metaFlow.collectAsStateWithLifecycle()
    val watch = rememberCloudWatchState()
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var year by rememberSaveable { mutableStateOf<String?>(null) }
    var watchedFilterName by rememberSaveable { mutableStateOf(LibraryWatchedFilter.ALL.name) }
    val watchedFilter = remember(watchedFilterName) {
        runCatching { LibraryWatchedFilter.valueOf(watchedFilterName) }.getOrDefault(LibraryWatchedFilter.ALL)
    }
    var menuId by remember(state.scope, state.path) { mutableStateOf<String?>(null) }

    val built = remember(active, here, state.shown, state.folderCards) {
        if (active && here != null) DiscoverGridCards.build(here.first, here.second, state.shown, state.folderCards)
        else DiscoverGridCards(emptyList(), emptyMap())
    }
    val cards = built.cards
    val byId = remember(cards) { cards.associateBy(CloudCard::id) }
    val sort = effectiveLibrarySortOption(displaySettings.sortOption, LibrarySourceMode.LOCAL)
    val watchedKeys = remember(cards, watched.watchedKeys, watch) { cloudWatchedKeys(cards, watched.watchedKeys, watch::isWatched) }
    val projection = remember(cards, meta, displaySettings.selectedType, sort, genre, year, watchedFilter, watchedKeys, fullyWatchedSeriesKeys) {
        buildCloudProjection(
            sections = buildCloudSections(cards) { id -> meta[id] },
            selectedType = displaySettings.selectedType,
            sortOption = sort,
            selectedGenre = genre,
            selectedYear = year,
            watchedFilter = watchedFilter,
            isWatched = { item ->
                WatchingState.isPosterWatched(
                    watchedKeys = watchedKeys,
                    item = item.toMetaPreview(),
                    fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                )
            },
        )
    }

    // The line under a poster: the localised counts, looked up here because the card rows are not composable.
    val episodeCounts = remember(cards) {
        cards.filter { it.kind == CloudCardKind.Series && it.episodeCount > 0 }.map { it.episodeCount }.toSet()
    }
    val videoCounts = remember(cards) { cards.map { it.videos }.filter { it > 0 }.toSet() }
    val episodeLines by produceState(emptyMap<Int, String>(), episodeCounts) {
        value = episodeCounts.associateWith { getPluralString(Res.plurals.downloads_episodes, it, it) }
    }
    val videoLines by produceState(emptyMap<Int, String>(), videoCounts) {
        value = videoCounts.associateWith { getPluralString(Res.plurals.rclone_video_count, it, it) }
    }
    val releaseInfoFor = remember(byId, episodeLines, videoLines) {
        { item: LibraryItem ->
            val card = byId[item.id]
            cloudCardLine(
                year = item.releaseInfo,
                episodes = card?.takeIf { it.kind == CloudCardKind.Series }?.let { episodeLines[it.episodeCount] },
                videos = card?.videos?.takeIf { it > 0 }?.let { videoLines[it] },
            )
        }
    }

    val selectedIds = remember(cards, state.selection) {
        if (state.selection.isEmpty()) emptySet<String>() else cards.filter { built.selectKey(it) in state.selection }.mapTo(HashSet()) { it.id }
    }
    val entryIds = remember(projection.entries) { projection.entries.map { it.item.type to it.item.id } }
    if (active) {
        CloudMetaFeeder(listState = listState, entries = entryIds, columns = columns, cardsById = byId)
        // A folder row is checked for being a series once it is near the screen, two walks at a time (see requestFolderCard).
        LaunchedEffect(entryIds, columns) {
            val asked = HashSet<String>()
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { info -> info.key } }.collect { keys ->
                for (id in cloudVisibleCardIds(entryIds, columns, keys)) {
                    val card = byId[id] ?: continue
                    if (card.kind != CloudCardKind.Folder || !asked.add(id)) continue
                    launch { actions.onFolderCard(card.remote, card.path) }
                }
            }
        }
        menuId?.let { id ->
            byId[id]?.let { card ->
                val dismiss = { menuId = null }
                val file = built.files[card.id]
                val folder = card.path.takeIf { file == null }
                val hint = folder?.let { state.prefs.hintsOf(card.remote)[it] }
                actions.cardMenu(
                    card,
                    rowExtras(dismiss, built.selectKey(card), card.remote.takeIf { folder != null }, folder, hint, actions),
                    dismiss,
                )
            }
        }
    }
    if (!active) return null
    return CloudGridModel(
        projection = projection,
        sortOption = sort,
        watchedFilter = watchedFilter,
        columns = columns,
        releaseInfoFor = releaseInfoFor,
        watchedKeys = watchedKeys,
        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
        selectedIds = selectedIds,
        onGenre = { genre = it },
        onYear = { year = it },
        onWatched = { watchedFilterName = it.name },
        onClick = { item ->
            val card = byId[item.id]
            if (card != null) {
                val hit = built.files[card.id]
                when {
                    state.selecting -> actions.onToggleSelect(built.selectKey(card))
                    hit != null -> actions.onVideo(hit.toMetaPreview())
                    card.kind == CloudCardKind.Folder -> actions.onEnter(RclonePaths.name(card.path))
                    else -> actions.onPlaylist(card.toPreview())
                }
            }
        },
        onLongClick = { item, _ -> menuId = byId[item.id]?.id },
    )
}

/** The controls (type, sort, genre, year, watched) and the poster rows of [grid], under the folder summary. */
@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.cloudPosterGrid(grid: CloudGridModel) {
    stickyHeader(key = "cloud-grid-controls:${grid.sortOption}") {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .appBackgroundCover(MaterialTheme.colorScheme.background)
                    .nuvioConsumePointerEvents(),
            )
            LibrarySavedControls(
                layoutMode = LibraryLayoutMode.VERTICAL,
                sourceMode = LibrarySourceMode.LOCAL,
                sortOption = grid.sortOption,
                verticalProjection = grid.projection,
                watchedFilter = grid.watchedFilter,
                onSectionSelected = {},
                onTypeSelected = LibraryDisplaySettingsRepository::setSelectedType,
                onGenreSelected = grid.onGenre,
                onYearSelected = grid.onYear,
                onWatchedFilterSelected = grid.onWatched,
                onSortSelected = LibraryDisplaySettingsRepository::setSortOption,
                modifier = libraryContentTransitionModifier()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 14.dp),
            )
        }
    }
    libraryVerticalContent(
        projection = grid.projection,
        columns = grid.columns,
        releaseInfoFor = grid.releaseInfoFor,
        watchedKeys = grid.watchedKeys,
        fullyWatchedSeriesKeys = grid.fullyWatchedSeriesKeys,
        // Custom poster patterns build urls from imdb ids; a cloud card has none.
        posterPattern = "",
        onPosterClick = grid.onClick,
        onPosterLongClick = grid.onLongClick,
        selectedIds = grid.selectedIds,
    )
}

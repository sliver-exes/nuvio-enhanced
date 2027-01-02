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
import com.nuvio.app.features.home.components.HomeEmptyStateCard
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
import com.nuvio.app.features.library.buildCloudSectionsOf
import com.nuvio.app.features.library.cloudCardLine
import com.nuvio.app.features.library.CloudItemCache
import com.nuvio.app.features.library.CloudRowIndex
import com.nuvio.app.features.library.cloudRelevantMeta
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
import nuvio.composeapp.generated.resources.rclone_discover_empty
import nuvio.composeapp.generated.resources.rclone_video_count
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.stringResource

/*
 * Discover > Cloud as a poster grid: the folders, films and series of the open folder as the same cards, controls, eye
 * badge and long-press menu as Library > Downloaded. The cards are built here from the folder view ([DiscoverGridCards],
 * pure), the rest is Downloaded's own pieces (buildCloudSections/Projection, LibrarySavedControls, libraryVerticalContent).
 */

/** The cards of one open folder, and which of them are files (id to the index row). */
internal class DiscoverGridCards(
    val cards: List<CloudCard>,
    val files: Map<String, IndexHit>,
    /** Titles view: the series group behind each Series card (it decides how the card opens). */
    val groups: Map<String, SeriesGroup> = emptyMap(),
) {
    /** The key the selection set holds for [card] (see [CloudSelect]). */
    fun selectKey(card: CloudCard): String =
        files[card.id]?.let(CloudSelect::fileKey) ?: CloudSelect.folderKey(card.remote, card.path)

    companion object {
        /** The list of remotes: one folder card per remote (its path is the remote's root, ""). */
        fun root(remotes: List<String>): DiscoverGridCards = DiscoverGridCards(remotes.map(::remoteCard), emptyMap())

        /** A scoped search: the cards as found; a Movie card is its file. */
        fun search(found: List<CloudCard>): DiscoverGridCards {
            val files = LinkedHashMap<String, IndexHit>()
            for (card in found) if (card.kind == CloudCardKind.Movie) card.anchor?.let { files[card.id] = it }
            return DiscoverGridCards(found, files)
        }

        /** The Titles view: Series cards first (from the groups), then Movie cards, as the Titles view orders them. */
        fun titles(view: TitlesView): DiscoverGridCards {
            val cards = ArrayList<CloudCard>(view.series.size + view.movies.size)
            val files = LinkedHashMap<String, IndexHit>()
            val groups = LinkedHashMap<String, SeriesGroup>()
            view.series.forEachIndexed { index, group ->
                val episodes = group.episodes
                val first = episodes.firstOrNull()?.hit ?: return@forEachIndexed
                val card = CloudCard(
                    id = RclonePlaylistRefs.seriesRef(group.remote, group.key).encode(),
                    kind = CloudCardKind.Series,
                    remote = group.remote,
                    path = first.path,
                    title = group.title,
                    year = group.year,
                    episodes = episodes.take(RcloneCloudLibrary.EPISODE_CAP).map { CloudEpisode(it.season, it.episode, it.hit.remote, it.hit.path) },
                    episodesTruncated = episodes.size > RcloneCloudLibrary.EPISODE_CAP,
                    anchor = first,
                    rank = index,
                )
                groups[card.id] = group
                cards += card
            }
            view.movies.forEachIndexed { index, hit ->
                val card = RcloneCloudLibrary.cardForFile(hit, view.series.size + index)
                if (card.id in files || card.id in groups) return@forEachIndexed
                files[card.id] = hit
                cards += card
            }
            return DiscoverGridCards(cards, files, groups)
        }

        /**
         * Folders first (a series folder as its Series card once resolved), then the videos and the archives.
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
                val card = if (RcloneArchiveRows.isArchive(hit.name)) RcloneCloudLibrary.archiveCard(hit) else RcloneCloudLibrary.cardForFile(hit)
                if (card.id in files) continue
                files[card.id] = hit
                cards += card
            }
            return DiscoverGridCards(cards, files)
        }
    }
}

/** The remote as a folder card: its path is the root of the remote, its name the remote's name. */
internal fun remoteCard(remote: String): CloudCard =
    CloudCard(id = RcloneCloudIds.folderId(remote, ""), kind = CloudCardKind.Folder, remote = remote, path = "", title = remote, year = null)

/** What Discover > Cloud shows as poster cards. Every view is the grid: there is no row layout. */
internal enum class CloudGridView { Root, Folder, Titles, Search }

/** The Titles view is read from the index: it is on only when asked for and a remote in scope has an index. */
internal fun cloudTitlesMode(state: RcloneDiscoverState, indexRuns: Map<String, IndexRunState>): Boolean =
    state.titlesMode && RcloneTitlesAvailability.offered(state.scope?.let { listOf(it) } ?: state.activeRemotes, indexRuns)

/** The view the grid draws for [state]; null only when no remote is connected (the empty state card shows instead). */
internal fun cloudGridView(state: RcloneDiscoverState, titlesMode: Boolean): CloudGridView? = when {
    state.activeRemotes.isEmpty() -> null
    state.searching -> CloudGridView.Search
    titlesMode -> CloudGridView.Titles
    RcloneDiscover.resolve(state.scope, state.path) == null -> CloudGridView.Root
    else -> CloudGridView.Folder
}

/** The cards of [state] for [view], pure. */
internal fun cloudGridCards(state: RcloneDiscoverState, view: CloudGridView?): DiscoverGridCards {
    val here = RcloneDiscover.resolve(state.scope, state.path)
    return when (view) {
        null -> DiscoverGridCards(emptyList(), emptyMap())
        CloudGridView.Root -> DiscoverGridCards.root(state.shown.folders)
        CloudGridView.Folder -> if (here == null) DiscoverGridCards(emptyList(), emptyMap())
        else DiscoverGridCards.build(here.first, here.second, state.shown, state.folderCards)
        CloudGridView.Titles -> DiscoverGridCards.titles(state.titles)
        CloudGridView.Search -> DiscoverGridCards.search(state.searchCards)
    }
}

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
    /** Cards of files that cannot be played now (offline, no local copy): drawn faded. */
    val dimmedIds: Set<String>,
    val onGenre: (String?) -> Unit,
    val onYear: (String?) -> Unit,
    val onWatched: (LibraryWatchedFilter) -> Unit,
    val onClick: (LibraryItem) -> Unit,
    val onLongClick: (LibraryItem, LibrarySection) -> Unit,
)

/**
 * The model of the poster grid of Discover > Cloud (list of remotes, open folder, Titles view, search), or null when no
 * remote is connected. Also hosts what runs beside the grid: the metadata
 * feed of the cards on screen, the folder resolver of the folders on screen, and the long-press menu.
 */
@Composable
internal fun rememberCloudGridModel(
    state: RcloneDiscoverState,
    columns: Int,
    listState: LazyListState,
    actions: RcloneDiscoverActions,
    indexRuns: Map<String, IndexRunState> = emptyMap(),
): CloudGridModel? {
    val gridView = cloudGridView(state, cloudTitlesMode(state, indexRuns))
    val active = gridView != null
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

    val built = remember(gridView, state.scope, state.path, state.shown, state.folderCards, state.titles, state.searchCards, state.activeRemotes) {
        cloudGridCards(state, gridView)
    }
    val cards = built.cards
    val byId = remember(cards) { cards.associateBy(CloudCard::id) }
    val sort = effectiveLibrarySortOption(displaySettings.sortOption, LibrarySourceMode.LOCAL)
    val watchedKeys = remember(cards, watched.watchedKeys, watch) { cloudWatchedKeys(cards, watched.watchedKeys, watch::isWatched) }
    // Only the metadata of the cards on screen matters: a poster arriving for another folder changes nothing here, and
    // a card whose metadata did not change keeps its item (see CloudItemCache), so 5,000 cards are not rebuilt per poster.
    val shownMeta = remember(cards, meta) { cloudRelevantMeta(cards, meta) }
    val itemCache = remember { CloudItemCache() }
    val projection = remember(cards, shownMeta, displaySettings.selectedType, sort, genre, year, watchedFilter, watchedKeys, fullyWatchedSeriesKeys) {
        buildCloudProjection(
            sections = buildCloudSectionsOf(cards) { card -> itemCache.item(card, shownMeta[card.id]) },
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
    val releaseInfoFor = remember(byId, built, episodeLines, videoLines) {
        { item: LibraryItem ->
            val card = byId[item.id]
            val file = built.files[item.id]
            cloudCardLine(
                year = item.releaseInfo,
                episodes = card?.takeIf { it.kind == CloudCardKind.Series }?.let { episodeLines[it.episodeCount] },
                videos = card?.videos?.takeIf { it > 0 }?.let { videoLines[it] },
                fileInfo = file?.let(::hitSubtitle),
            )
        }
    }
    // Offline: a file with no local copy is faded, like its row was. Normal (online) marks cost nothing.
    val marks = rememberOfflineMarks()
    val dimmedIds = remember(built, marks) {
        built.files.filter { (_, hit) -> marks.of(hit) == OfflineMark.Unavailable }.keys
    }

    val selectedIds = remember(cards, state.selection, gridView) {
        if (state.selection.isEmpty() || gridView != CloudGridView.Folder) emptySet<String>() else cards.filter { built.selectKey(it) in state.selection }.mapTo(HashSet()) { it.id }
    }
    val entryIds = remember(projection.entries) { projection.entries.map { it.item.type to it.item.id } }
    if (active) {
        CloudMetaFeeder(listState = listState, entries = entryIds, columns = columns, cardsById = byId)
        // A folder card is checked for being a series once it is near the screen, two walks at a time (see requestFolderCard).
        if (gridView == CloudGridView.Folder) LaunchedEffect(entryIds, columns) {
            val asked = HashSet<String>()
            val rowIndex = CloudRowIndex(entryIds, columns)
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { info -> info.key } }.collect { keys ->
                for (id in rowIndex.visibleCardIds(keys)) {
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
                val folder = card.path.takeIf { gridView != CloudGridView.Titles && file == null && card.kind != CloudCardKind.Movie }
                val hint = folder?.let { state.prefs.hintsOf(card.remote)[it] }
                val key = built.selectKey(card).takeIf { gridView == CloudGridView.Folder }
                actions.cardMenu(
                    card,
                    rowExtras(dismiss, key, card.remote.takeIf { folder != null }, folder, hint, actions, download = file),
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
        dimmedIds = dimmedIds,
        onGenre = { genre = it },
        onYear = { year = it },
        onWatched = { watchedFilterName = it.name },
        onClick = { item ->
            val card = byId[item.id]
            if (card != null) {
                val hit = built.files[card.id]
                val group = built.groups[card.id]
                when {
                    gridView == CloudGridView.Root -> actions.onEnter(card.remote)
                    state.selecting && gridView == CloudGridView.Folder -> actions.onToggleSelect(built.selectKey(card))
                    gridView == CloudGridView.Search && card.kind == CloudCardKind.Folder ->
                        actions.onGoTo(CloudSearchScoping.discoverPath(state.scope, card.remote, card.path))
                    // A Titles series whose episode numbers came from the folder type opens its first file: the index
                    // cannot find the episodes again by title.
                    group != null && !RcloneTitles.opensAsSeries(group) ->
                        group.episodes.firstOrNull()?.let { actions.onVideo(it.hit.toMetaPreview()) }
                    hit != null -> actions.onVideo(
                        hit.toMetaPreview().let { base ->
                            if (gridView == CloudGridView.Folder) RcloneSiblings.preview(hit, built.files.values, base) else base // fork:cloud:siblings
                        },
                    )
                    card.kind == CloudCardKind.Folder -> actions.onEnter(RclonePaths.name(card.path))
                    else -> actions.onPlaylist(card.toPreview())
                }
            }
        },
        // A remote has no card menu (its root is not a folder to download, hide or mark).
        onLongClick = { item, _ -> if (gridView != CloudGridView.Root) menuId = byId[item.id]?.id },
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
        dimmedIds = grid.dimmedIds,
    )
    // Never a blank screen: a view whose filters leave nothing (or that holds nothing) shows the normal empty card.
    if (grid.projection.entries.isEmpty()) {
        item(key = "cloud-grid-empty") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_discover_empty),
                message = "",
            )
        }
    }
}

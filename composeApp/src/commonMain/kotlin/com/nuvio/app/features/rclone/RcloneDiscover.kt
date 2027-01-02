package com.nuvio.app.features.rclone

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.search.DiscoverCatalogOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.media_cloud
import nuvio.composeapp.generated.resources.rclone_discover_all_active
import org.jetbrains.compose.resources.getString

/** The Discover type that lists the cloud (rclone) files. */
internal const val RCLONE_DISCOVER_TYPE = "cloud"

private const val ALL_KEY = "cloud:all"

/** Key prefix of the catalogues a folder type hint adds under Movies, Series and Anime. */
internal const val HINT_KEY_PREFIX = "cloudhint:"

private const val HINT_FEED_LIMIT = 500

/** Rows of a folder read from the index at a time. */
private const val PAGE_SIZE = 200

/** Typing in the folder filter waits this long for a pause before it queries. */
private const val FILTER_DEBOUNCE_MS = 200L

/** The whole child list of an indexed folder is read once for the filter; no folder comes near this. */
private const val FILTER_LOAD_LIMIT = 100_000

/** The Titles view reads this many of the newest files of each remote. */
private const val TITLES_PER_REMOTE = 2000

/** A cloud file as a catalogue id: "rclone:<remote>:<escaped path>". Details and streams recognise it by the prefix. */
internal data class RcloneItemRef(val remote: String, val path: String) {
    fun encode(): String = PREFIX + escape(remote) + ":" + escape(path)

    companion object {
        const val PREFIX = "rclone:"

        fun isRcloneId(id: String?): Boolean = id?.startsWith(PREFIX) == true

        fun parse(id: String?): RcloneItemRef? {
            if (id == null || !id.startsWith(PREFIX)) return null
            val body = id.removePrefix(PREFIX)
            val colon = body.indexOf(':')
            if (colon <= 0 || colon == body.lastIndex) return null
            return RcloneItemRef(unescape(body.substring(0, colon)) ?: return null, unescape(body.substring(colon + 1)) ?: return null)
        }

        // Ids travel in routes and storage keys: keep the characters that split or end them out of the path.
        private val escapes = listOf("%" to "%25", ":" to "%3A", "/" to "%2F", "?" to "%3F", "#" to "%23", "&" to "%26", " " to "%20")

        private fun escape(path: String): String = escapes.fold(path) { text, (raw, coded) -> text.replace(raw, coded) }

        private fun unescape(text: String): String? {
            // The reverse order, with "%25" last so that "%2520" comes back as "%20" and not as a space.
            var out = text
            for ((raw, coded) in escapes.asReversed()) out = out.replace(coded, raw)
            return out.takeIf { it.isNotEmpty() }
        }
    }
}

/** What a cloud file is called in lists: the parsed title with year or SxxEyy, else the file name. */
internal fun cloudDisplayName(hit: IndexHit): String {
    val title = hit.title?.takeIf { it.isNotBlank() } ?: return hit.name
    val season = hit.season
    val episode = hit.episode
    val tail = when {
        episode != null -> " S" + (season ?: 1).toString().padStart(2, '0') + "E" + episode.toString().padStart(2, '0')
        hit.year != null -> " (${hit.year})"
        else -> ""
    }
    return title + tail
}

/**
 * What tapping a file opens. A file that parses as SxxEyy, or sits under a Series or Anime type hint, opens as an
 * episode of its series (the series page, on that season and episode), like an addon episode does; the rest open
 * as a film. Pure given [prefs].
 */
internal fun IndexHit.toMetaPreview(prefs: RcloneBrowseState = RcloneBrowsePrefs.state.value): MetaPreview {
    val hints = prefs.hintsOf(remote)
    val folder = RclonePaths.parent(path)
    val hintFolder = RcloneHints.effectivePath(hints, folder)
    val hint = hintFolder?.let { hints[it] }
    val adjusted = RcloneHints.adjust(this, hint)
    val episode = adjusted.episode
    if (episode != null) {
        val focus = (adjusted.season ?: 1) to episode
        val key = RcloneNameParser.normalizeTitle(title.orEmpty())
        if (RcloneNameParser.parse(name).episode != null && key.isNotEmpty()) {
            return MetaPreview(
                id = RclonePlaylistRefs.seriesRef(remote, key, focus).encode(),
                type = "series",
                name = title.orEmpty(),
            )
        }
        if (hintFolder != null && (hint == FolderHint.Series || hint == FolderHint.Anime)) {
            return MetaPreview(
                id = RclonePlaylistRefs.folderRef(remote, hintFolder, null, hinted = true, focus = focus).encode(),
                type = "series",
                name = adjusted.title ?: RclonePaths.name(hintFolder),
            )
        }
    }
    return MetaPreview(id = RcloneItemRef(remote, path).encode(), type = "movie", name = cloudDisplayName(this))
}

/** The folder under the path bar: names sorted like a file manager, folders first on screen. */
internal class CloudFolderView(
    val folders: List<String>,
    val videos: List<IndexHit>,
    /** More pages of this folder are waiting in the index; the list asks for them as it scrolls to its end. */
    val hasMore: Boolean = false,
    /** The remote this folder was listed live from because the index does not hold it yet; null: read from the index. */
    val liveFrom: String? = null,
    /** The remote's live listing failed and these are the index's (possibly incomplete) rows for the folder; null otherwise. */
    val savedFrom: String? = null,
    /** Rows left out because their folder is in the Excluded list; the empty state says so instead of "No videos here". */
    val hiddenExcluded: Int = 0,
)

internal data class RcloneDiscoverState(
    /** null: every active remote; else the one remote. */
    val scope: String? = null,
    val activeRemotes: List<String> = emptyList(),
    /** For [scope] null the first segment is the remote; "" is the list of remotes. */
    val path: String = "",
    val view: CloudFolderView = CloudFolderView(emptyList(), emptyList()),
    val loading: Boolean = false,
    val query: String = "",
    /** Scoped cloud search: the cards under the open folder (and its subfolders) that match [query]. */
    val searchCards: List<CloudCard> = emptyList(),
    /** Remotes whose search rows came from a live listing, and whether some rows may be missing (see [CloudSearchResult]). */
    val searchLiveFrom: List<String> = emptyList(),
    val searchIncomplete: Boolean = false,
    val searchBusy: Boolean = false,
    /** Multi-select: keys from [CloudSelect]. Non-empty means selection mode. Cleared when the open folder changes. */
    val selection: Set<String> = emptySet(),
    /** Folder rows upgraded to a Series card where [RcloneCloudLibrary.cardForFolder] detects one, keyed by [CloudCards.key]. */
    val folderCards: Map<String, CloudCard> = emptyMap(),
    /** Titles view (movies and series grouped from the index) instead of the folder view. */
    val titlesMode: Boolean = false,
    val titles: TitlesView = TitlesView(emptyList(), emptyList()),
    val filter: IndexFilter = IndexFilter(),
    val prefs: RcloneBrowseState = RcloneBrowseState(),
    val loadingMore: Boolean = false,
    /** The live listing of the open folder failed; the screen shows it with Retry. Null: no error. */
    val liveError: RcloneListState.Failed? = null,
    /** The "Filter this folder" box: open or not, and what it holds. Cleared when the open folder changes. */
    val filterOpen: Boolean = false,
    val filterText: String = "",
    /** The open folder narrowed by [filterText]; null while nothing is typed. */
    val filterView: CloudFolderView? = null,
    /** (matching, all) entries of the folder for the "N of M" line. */
    val filterCounts: Pair<Int, Int>? = null,
    val filtering: Boolean = false,
    /** Folders opened by [RcloneLoneChild]: a lone child named like its parent. The breadcrumb shows the pair once; Back skips it. */
    val merged: Set<String> = emptySet(),
) {
    val searching: Boolean get() = query.isNotBlank()

    val selecting: Boolean get() = selection.isNotEmpty()

    /** The top-bar back button and the system back gesture have something to do: leave selection, or go up a folder. */
    val canGoBack: Boolean get() = selecting || path.isNotEmpty()

    /** What the folder list shows: the filtered rows while a filter is typed, else the whole folder. */
    val shown: CloudFolderView get() = filterView ?: view
}

/**
 * Discover's Type "Cloud": browsing and searching the local index of the active remotes. Search and Titles never call rclone; a folder the
 * index does not hold yet is listed live, once, when the user opens it (see [RcloneLiveLogic]).
 * With the scope "All active" the top level lists the remotes and the path starts with the remote's name.
 */
internal object RcloneDiscover {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(RcloneDiscoverState())
    val state: StateFlow<RcloneDiscoverState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var moreJob: Job? = null
    private var pager: FolderPager? = null
    private var filterJob: Job? = null
    private var interrupted = false

    private val folderCardLimit = Semaphore(2)

    init {
        // The Titles choice, the excluded folders and the hints live in RcloneBrowsePrefs; a change redraws the view.
        scope.launch {
            RcloneBrowsePrefs.state.collect { prefs ->
                val before = _state.value.prefs
                _state.update { it.copy(prefs = prefs, titlesMode = prefs.titlesView) }
                if (before != prefs) {
                    RcloneLive.cache.clear() // live listings are cached with the exclusions applied
                    _state.update { it.copy(folderCards = emptyMap()) }
                    load(_state.value.path)
                    if (_state.value.query.isNotBlank()) search(_state.value.query)
                }
            }
        }
    }

    /** The catalogue entries of the Type: "All active" and one per active remote. */
    fun catalogOptions(active: List<String>): List<DiscoverCatalogOption> {
        if (active.isEmpty()) return emptyList()
        val all = runBlocking { getString(Res.string.rclone_discover_all_active) }
        return (listOf(ALL_KEY to all) + active.map { "cloud:$it" to it }).map { (key, label) ->
            DiscoverCatalogOption(
                key = key,
                addonName = "rclone",
                manifestUrl = "",
                type = RCLONE_DISCOVER_TYPE,
                catalogId = key.removePrefix("cloud:"),
                catalogName = label,
            )
        }
    }

    /**
     * Folder type hints (Movies, Series, Anime) also list their folders under that Discover Type, as one more
     * catalogue named "Cloud". Types with no hinted folder get none. Other has no type.
     */
    fun hintCatalogOptions(active: List<String>): List<DiscoverCatalogOption> {
        if (active.isEmpty()) return emptyList() // no cloud remote: the prefs file is not read
        val hints = RcloneBrowsePrefs.state.value.hints.filterKeys { it in active }
        if (hints.isEmpty()) return emptyList()
        val label = runBlocking { getString(Res.string.media_cloud) }
        return FolderHint.values().mapNotNull { hint ->
            val type = hint.discoverType ?: return@mapNotNull null
            if (RcloneHintFeed.foldersFor(hints, hint).isEmpty()) return@mapNotNull null
            DiscoverCatalogOption(
                key = HINT_KEY_PREFIX + hint.key,
                addonName = "rclone",
                manifestUrl = "",
                type = type,
                catalogId = "cloudhint",
                catalogName = label,
            )
        }
    }

    /** The items of a hint catalogue: the files under the folders marked [hint], index first, a live listing for a folder the index has not listed. */
    suspend fun hintFeed(hint: FolderHint, active: List<String>): List<MetaPreview> {
        val prefs = RcloneBrowsePrefs.state.value
        val hints = prefs.hints.filterKeys { it in active }
        val folders = RcloneHintFeed.topLevel(RcloneHintFeed.foldersFor(hints, hint))
        val rows = ArrayList<IndexHit>()
        for ((remote, folder) in folders) {
            val excluded = prefs.excluded(remote)
            rows += RclonePlaylists.collect(folder, HINT_FEED_LIMIT) { RcloneFolderSource.children(remote, it) }
                .filterNot { RcloneExclude.isExcluded(it.path, excluded) }
                .map { RcloneHints.adjustFor(it, prefs.hintsOf(remote)) }
        }
        return if (hint == FolderHint.Movies) {
            rows.map { it.toMetaPreview() }
        } else {
            val view = RcloneTitles.group(rows)
            view.series.map { group ->
                if (RcloneTitles.opensAsSeries(group)) {
                    MetaPreview(id = RclonePlaylistRefs.seriesRef(group.remote, group.key).encode(), type = "series", name = group.title)
                } else {
                    group.episodes.first().hit.toMetaPreview()
                }
            } + view.movies.map { it.toMetaPreview() }
        }
    }

    /** The remote a catalogue key stands for; null for "All active". */
    fun remoteOf(catalogKey: String?): String? = catalogKey?.takeIf { it != ALL_KEY }?.removePrefix("cloud:")

    /** Called when the Type is Cloud and the catalogue or the active remotes change. Starts at the top. */
    fun open(catalogKey: String?, active: List<String>) {
        val remote = remoteOf(catalogKey)?.takeIf { it in active }
        val current = _state.value
        if (current.scope == remote && current.activeRemotes == active && catalogKey != null) {
            // Left while a live listing was loading (see pause): open the folder again.
            if (interrupted) load(current.path)
            applyPendingFolder() // fork:cloud:library-folder
            return
        }
        interrupted = false
        _state.value = RcloneDiscoverState(scope = remote, activeRemotes = active, query = current.query)
        load("")
        if (current.query.isNotBlank()) search(current.query)
        applyPendingFolder() // fork:cloud:library-folder
    }

    // region fork:cloud:library-folder

    private var pendingFolder: LibraryFolderTarget? = null

    /** The Discover catalogue that lists [remote]: its own while it is active, else "All active" (the path then starts with the remote). */
    fun catalogKeyFor(remote: String, active: List<String>): String = if (remote in active) "cloud:$remote" else ALL_KEY

    /**
     * A folder saved in the Library was tapped: the browser opens at [target] as soon as Cloud is on screen with the
     * catalogue [LibraryFolderTarget.catalogKey]; at once when it already is.
     */
    fun openFolder(target: LibraryFolderTarget) {
        pendingFolder = target
        applyPendingFolder()
    }

    private fun applyPendingFolder() {
        val pending = pendingFolder ?: return
        val state = _state.value
        // Any other scope is not ready: the catalogue change makes Search call open() for the wanted one, which comes back here.
        if (state.activeRemotes.isEmpty() || state.scope != pending.scope) return
        pendingFolder = null
        interrupted = false
        goTo(pending.path)
    }

    // endregion

    fun goTo(path: String) {
        load(path)
        rescope()
    }

    fun enter(folder: String) {
        load(if (_state.value.path.isEmpty()) folder else _state.value.path + "/" + folder)
        rescope()
    }

    /** A query is set and the folder changed (a breadcrumb, a folder result, Back): the search runs again under the new folder. */
    private fun rescope() {
        val text = _state.value.query
        if (text.isNotBlank()) search(text)
    }

    fun up() {
        val path = _state.value.path
        load(RcloneLoneChild.upFrom(path, _state.value.merged))
        rescope()
    }

    fun refresh() {
        _state.update { it.copy(folderCards = emptyMap()) }
        load(_state.value.path, force = true)
    }

    /** The Retry of a failed live listing: asks the remote again, skipping the cached copies. */
    fun retry() = load(_state.value.path, force = true)

    /** Discover left the Cloud view: a live listing still on its way is cancelled, and opened again on return. */
    fun pause() {
        val job = loadJob
        if (job != null && job.isActive && _state.value.loading) {
            job.cancel()
            interrupted = true
        }
    }

    /** A live listing failed: [failure] says why. Carried out of [folderView] so [load] can show it. */
    private class LiveFailed(val failure: RcloneListState.Failed) : Exception()

    private fun load(path: String, force: Boolean = false) {
        loadJob?.cancel()
        moreJob?.cancel()
        pager = null
        interrupted = false
        val current = _state.value
        // Leaving the folder clears its filter; a reload of the same folder keeps it and applies it to the new rows.
        val sameFolder = current.path == path
        if (!sameFolder) {
            filterJob?.cancel()
        }
        filterBase = null
        _state.update {
            val loading = it.copy(path = path, loading = true, loadingMore = false, liveError = null)
            if (sameFolder) loading else loading.copy(selection = emptySet(), filterOpen = false, filterText = "", filterView = null, filterCounts = null, filtering = false)
        }
        loadJob = scope.launch {
            var failure: RcloneListState.Failed? = null
            val view = try {
                folderView(current.scope, current.activeRemotes, path, force)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveFailed) {
                failure = e.failure
                CloudFolderView(emptyList(), emptyList())
            } catch (e: Exception) {
                CloudFolderView(emptyList(), emptyList())
            }
            val titles = if (_state.value.titlesMode && !_state.value.searching) {
                try {
                    titlesFor(current.scope, current.activeRemotes, null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TitlesView(emptyList(), emptyList())
                }
            } else {
                null
            }
            val lone = if (failure == null) RcloneLoneChild.of(path, view) else null
            if (lone != null) {
                // A folder whose only content is one folder of the same name (a combine's upstream, say): show that
                // folder's contents directly, with one breadcrumb.
                val inner = RclonePaths.join(path, lone)
                _state.update { if (it.path == path) it.copy(merged = it.merged + inner) else it }
                load(inner, force)
                return@launch
            }
            _state.update {
                if (it.path == path) it.copy(view = view, titles = titles ?: it.titles, loading = false, liveError = failure) else it
            }
            if (_state.value.path == path && _state.value.filterText.isNotBlank()) applyFilter(immediately = true)
        }
    }

    // ---- the filter of the open folder --------------------------------------------------------------------------

    fun setFilterOpen(open: Boolean) {
        if (open) _state.update { it.copy(filterOpen = true) } else resetFilter()
    }

    fun setFilter(text: String) {
        _state.update { it.copy(filterText = text) }
        applyFilter()
    }

    private fun resetFilter() {
        filterJob?.cancel()
        filterBase = null
        _state.update { it.copy(filterOpen = false, filterText = "", filterView = null, filterCounts = null, filtering = false) }
    }

    /**
     * Narrows the open folder by the filter text, in memory. A live folder is already whole in [RcloneDiscoverState.view]
     * (its cached listing, no rclone call). An indexed folder arrives page by page, so the first time a filter is typed
     * its full child list is read from the index (existing queries, one large page, off the main thread) and every
     * later keystroke filters that list. A short pause in typing is waited for.
     */
    private fun applyFilter(immediately: Boolean = false) {
        filterJob?.cancel()
        val start = _state.value
        val text = start.filterText
        if (text.isBlank()) {
            _state.update { it.copy(filterView = null, filterCounts = null, filtering = false) }
            return
        }
        val path = start.path
        filterJob = scope.launch {
            if (!immediately) delay(FILTER_DEBOUNCE_MS)
            val current = _state.value
            if (current.path != path || current.filterText != text) return@launch
            _state.update { it.copy(filtering = true) }
            val base = try {
                filterBaseFor(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.view
            }
            val narrowed = withContext(Dispatchers.Default) { RcloneFolderFilter.apply(base, text) }
            val counts = RcloneFolderFilter.size(narrowed) to RcloneFolderFilter.size(base)
            _state.update {
                if (it.path == path && it.filterText == text) it.copy(filterView = narrowed, filterCounts = counts, filtering = false, loadingMore = false) else it
            }
        }
    }

    // The rows a filter works on: the shown folder when it is whole, else its full list from the index (kept for the folder).
    private var filterBase: Pair<String, CloudFolderView>? = null

    private suspend fun filterBaseFor(current: RcloneDiscoverState): CloudFolderView {
        val view = current.view
        val target = resolve(current.scope, current.path)
        if (target == null || !view.hasMore) return view
        filterBase?.takeIf { it.first == current.path }?.let { return it.second }
        moreJob?.cancel()
        val (remote, folder) = target
        val excluded = RcloneBrowsePrefs.excluded(remote)
        val folders = RcloneIndexing.childFolders(remote, folder, 0, FILTER_LOAD_LIMIT)
            .filterNot { RcloneExclude.isExcluded(RclonePaths.join(folder, it), excluded) }
        val videos = RcloneIndexing.childVideos(remote, folder, 0, FILTER_LOAD_LIMIT, archives = true)
            .filterNot { RcloneExclude.isExcluded(it.path, excluded) }
        return CloudFolderView(folders, videos, hasMore = false, liveFrom = view.liveFrom, savedFrom = view.savedFrom)
            .also { filterBase = current.path to it }
    }

    fun setTitlesMode(on: Boolean) = RcloneBrowsePrefs.setTitlesView(on)

    fun setGridView(on: Boolean) = RcloneBrowsePrefs.setGridView(on)

    fun toggleChip(chip: FilterChip) {
        _state.update { it.copy(filter = it.filter.toggle(chip)) }
        val text = _state.value.query
        if (text.isNotBlank()) search(text)
    }

    /** Excluding drops the rows from the browse and search results at once; the next index run deletes them. */
    fun setExcluded(remote: String, path: String, on: Boolean) {
        RcloneBrowsePrefs.setExcluded(remote, path, on)
        if (on) RcloneIndexing.start(listOf(remote))
    }

    fun setHint(remote: String, path: String, hint: FolderHint?) = RcloneBrowsePrefs.setHint(remote, path, hint)

    /** The Titles view: movies and series from the newest files of the scope (or from [hits] while searching). */
    private suspend fun titlesFor(scope: String?, active: List<String>, hits: List<IndexHit>?): TitlesView {
        val prefs = _state.value.prefs
        val remotes = scope?.let { listOf(it) } ?: active
        val rows = hits ?: remotes.flatMap { RcloneIndexing.recentVideos(it, 0, TITLES_PER_REMOTE) }
        val visible = rows.mapNotNull { hit ->
            if (RcloneExclude.isExcluded(hit.path, prefs.excluded(hit.remote))) return@mapNotNull null
            val hint = RcloneHints.effective(prefs.hintsOf(hit.remote), RclonePaths.parent(hit.path))
            if (hint == FolderHint.Other) null else RcloneHints.adjust(hit, hint)
        }
        return RcloneTitles.group(RcloneIndexDedupe.byNameAndSize(visible, remotes))
    }

    /**
     * Cloud-only search, scoped to the open folder and its subfolders ([CloudSearchScoping.of]; the remote list searches
     * every active remote). Never asks the addon search. Empty or too short a query clears the results; the Discover
     * search box feeds this while Type is Cloud, after its own debounce.
     */
    fun search(query: String) {
        searchJob?.cancel()
        val text = query.trim()
        _state.update {
            it.copy(
                query = text,
                selection = emptySet(),
                searchBusy = false,
                searchCards = if (text.isEmpty()) emptyList() else it.searchCards,
                searchLiveFrom = if (text.isEmpty()) emptyList() else it.searchLiveFrom,
                searchIncomplete = if (text.isEmpty()) false else it.searchIncomplete,
            )
        }
        if (text.isEmpty()) {
            // Back from the results: the Titles view shows the whole library again.
            if (_state.value.titlesMode) load(_state.value.path)
            return
        }
        if (!RcloneCloudSearch.isRunnable(text)) {
            _state.update { it.copy(searchCards = emptyList(), searchLiveFrom = emptyList(), searchIncomplete = false) }
            return
        }
        searchJob = scope.launch {
            val current = _state.value
            val place = CloudSearchScoping.of(current.scope, current.path)
            _state.update { if (it.query == text) it.copy(searchBusy = true) else it }
            val result = try {
                RcloneCloudSearch.run(place, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CloudSearchResult(emptyList(), incomplete = true)
            }
            val cards = CloudSearchScoping.keepUnder(result.cards, place)
            _state.update {
                if (it.query == text) {
                    it.copy(searchCards = cards, searchLiveFrom = result.liveFrom, searchIncomplete = result.incomplete, searchBusy = false)
                } else {
                    it
                }
            }
        }
    }

    // ---- multi-select, back, folder cards ------------------------------------------------------------------------

    fun toggleSelect(key: String) = _state.update { it.copy(selection = CloudSelect.toggle(it.selection, key)) }

    fun clearSelection() = _state.update { it.copy(selection = emptySet()) }

    /** Every folder and video on screen (the filtered rows while a filter is typed). */
    fun selectAll() = _state.update { it.copy(selection = CloudSelect.all(resolve(it.scope, it.path), it.shown)) }

    /**
     * Back, in order: leaves selection mode, else goes up one folder, else nothing (the host screen leaves).
     * [CloudBack.next] is the pure rule; this applies it.
     */
    fun back() {
        val s = _state.value
        when (CloudBack.next(s.selection, s.path, s.merged).step) {
            CloudBackStep.ClearSelection -> clearSelection()
            CloudBackStep.FolderUp -> up()
            CloudBackStep.Exit -> Unit
        }
    }

    /** Resolves the card of one folder row (one tree walk, at most two at a time) into [RcloneDiscoverState.folderCards]. A failure leaves the plain Folder card. */
    suspend fun requestFolderCard(remote: String, folder: String) {
        val key = CloudCards.key(remote, folder)
        if (key in _state.value.folderCards) return
        val card = folderCardLimit.withPermit {
            try {
                RcloneCloudLibrary.cardForFolder(remote, folder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                CloudCards.plainFolder(remote, folder)
            }
        }
        _state.update { it.copy(folderCards = it.folderCards + (key to card)) }
    }

    /** The cards of the ticked rows, files and folders; a folder not resolved yet counts as a plain Folder card. */
    internal fun selectedCards(state: RcloneDiscoverState = _state.value): List<CloudCard> =
        CloudSelect.cards(state, resolve(state.scope, state.path), state.folderCards)

    /** "Download" of the selection bar: exactly the ticked files go to the confirm sheet. Folders are not expanded. */
    fun downloadSelected() {
        val s = _state.value
        val here = resolve(s.scope, s.path) ?: return
        val files = CloudSelect.files(s)
        if (files.isEmpty()) return
        RcloneFolderDownloads.openSelected(here.first, files)
        clearSelection()
    }

    fun markSelected(watched: Boolean) {
        for (card in selectedCards()) {
            if (!card.supportsWatched) continue
            if (watched) RcloneCloudActions.markWatched(card) else RcloneCloudActions.markUnwatched(card)
        }
        clearSelection()
    }

    fun addSelectedToLibrary() {
        for (card in selectedCards()) RcloneCloudActions.addToLibrary(card)
        clearSelection()
    }

    internal fun parentOf(path: String): String = path.substringBeforeLast('/', "")

    /** Pure part of the folder listing: which remote and which folder of it a path means. Null: the remote list. */
    internal fun resolve(scope: String?, path: String): Pair<String, String>? =
        if (scope != null) {
            scope to path
        } else if (path.isEmpty()) {
            null
        } else {
            path.substringBefore('/') to path.substringAfter('/', "")
        }

    private suspend fun folderView(scope: String?, active: List<String>, path: String, force: Boolean = false): CloudFolderView {
        val target = resolve(scope, path) ?: return CloudFolderView(active.sortedWith(RcloneListing.naturalOrder), emptyList())
        val (remote, folder) = target
        // A switched-off remote is never asked, whatever the path says.
        if (remote !in active) return CloudFolderView(emptyList(), emptyList())
        // The index is a mirror: a folder it listed OK is read from it. A folder it has not listed (never, pending,
        // skipped) is listed live and written through into the index; so is any folder the user refreshes. If the live
        // call fails, the rows the index has are shown instead.
        if (RcloneLiveLogic.useLive(RcloneIndexing.folderListed(remote, folder), force)) {
            try {
                return liveView(remote, folder, force)
            } catch (e: LiveFailed) {
                val hasRows = RcloneIndexing.childFolders(remote, folder, 0, 1).isNotEmpty() ||
                    RcloneIndexing.childVideos(remote, folder, 0, 1, archives = true).isNotEmpty()
                if (!RcloneLiveLogic.fallBackToIndex(hasRows)) throw e
                val saved = indexView(remote, folder)
                return CloudFolderView(saved.folders, saved.videos, saved.hasMore, savedFrom = remote)
            }
        }
        val fromIndex = indexView(remote, folder)
        // The index says this folder is empty. Only a complete listing may say "No videos here": ask the remote once.
        if (RcloneLiveLogic.retryLive(fromIndex)) {
            try {
                return liveView(remote, folder, force)
            } catch (e: LiveFailed) {
                // Offline or failing: what the index has is all there is.
            }
        }
        return fromIndex
    }

    private suspend fun indexView(remote: String, folder: String): CloudFolderView {
        val fresh = FolderPager(
            pageSize = PAGE_SIZE,
            folders = { offset, limit -> RcloneIndexing.childFolders(remote, folder, offset, limit) },
            videos = { offset, limit -> RcloneIndexing.childVideos(remote, folder, offset, limit, archives = true) },
        )
        pager = fresh
        return nextView(CloudFolderView(emptyList(), emptyList()), remote, folder, fresh)
    }

    /** One non-recursive live listing of [folder], from the memory cache unless [force]; a failure is thrown as [LiveFailed]. */
    private suspend fun liveView(remote: String, folder: String, force: Boolean): CloudFolderView {
        if (!force) RcloneLive.cache.get(remote, folder)?.let { return it }
        return when (val answer = RcloneLibrary.listLive(remote, folder, force)) {
            is RcloneListState.Ready -> {
                // Write-through: the listing fills the index, so the next visit reads it from there.
                RcloneIndexing.recordLive(remote, folder, RcloneLiveLogic.entriesFor(folder, answer.folder), answer.folder.folders)
                RcloneLiveLogic.view(remote, folder, answer.folder, RcloneBrowsePrefs.excluded(remote))
                    .also { RcloneLive.cache.put(remote, folder, it) }
            }
            is RcloneListState.Failed -> throw LiveFailed(answer)
            RcloneListState.Loading -> throw LiveFailed(RcloneListState.Failed("still loading"))
        }
    }

    /** [old] plus the next page that has anything visible (excluded rows do not count), and whether more is left. */
    private suspend fun nextView(old: CloudFolderView, remote: String, folder: String, p: FolderPager): CloudFolderView {
        val excluded = RcloneBrowsePrefs.excluded(remote)
        var folders = old.folders
        var videos = old.videos
        var hidden = old.hiddenExcluded
        do {
            val page = p.next()
            val shownFolders = page.folders.filterNot { RcloneExclude.isExcluded(RclonePaths.join(folder, it), excluded) }
            val shownVideos = page.videos.filterNot { RcloneExclude.isExcluded(it.path, excluded) }
            hidden += (page.folders.size - shownFolders.size) + (page.videos.size - shownVideos.size)
            folders = folders + shownFolders
            videos = videos + shownVideos
        } while (!p.done && folders.size == old.folders.size && videos.size == old.videos.size)
        return CloudFolderView(folders, videos, hasMore = !p.done, liveFrom = old.liveFrom, savedFrom = old.savedFrom, hiddenExcluded = hidden)
    }

    /** The folder list scrolled to its end: reads the next page of the open folder. */
    fun loadMore() {
        val current = _state.value
        val p = pager ?: return
        val target = resolve(current.scope, current.path) ?: return
        // While a filter is typed the list is the whole folder; there is nothing more to page in.
        if (!current.view.hasMore || current.loadingMore || current.loading || current.titlesMode || current.searching || current.filterView != null) return
        val path = current.path
        _state.update { it.copy(loadingMore = true) }
        moreJob = scope.launch {
            val view = try {
                nextView(current.view, target.first, target.second, p)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.view.let { CloudFolderView(it.folders, it.videos, hasMore = false) }
            }
            _state.update { if (it.path == path && pager === p) it.copy(view = view, loadingMore = false) else it }
        }
    }
}

/** A folder that holds nothing but one folder with its own name is shown as that inner folder (one level, one breadcrumb). */
internal object RcloneLoneChild {
    /** The name of the lone child to open instead of [path], or null. The remote list (empty path) is never merged. */
    fun of(path: String, view: CloudFolderView): String? {
        if (path.isEmpty() || view.videos.isNotEmpty() || view.hasMore || view.folders.size != 1) return null
        val child = view.folders[0]
        return child.takeIf { it == path.substringAfterLast('/') }
    }

    /** Where Back goes from [path]: the parent, and one more up when [path] was opened by merging into its parent. */
    fun upFrom(path: String, merged: Set<String>): String {
        val parent = path.substringBeforeLast('/', "")
        return if (path in merged) parent.substringBeforeLast('/', "") else parent
    }
}

/** Keys of the multi-select set, and the rules that read it. Pure. */
internal object CloudSelect {
    fun fileKey(hit: IndexHit): String = "v:" + hit.remote + ":" + hit.path

    fun folderKey(remote: String, folder: String): String = "d:$remote:$folder"

    fun toggle(selection: Set<String>, key: String): Set<String> = if (key in selection) selection - key else selection + key

    /** Select all: every folder and every video (archives excluded) of [view]; nothing above the remotes ([here] null). */
    fun all(here: Pair<String, String>?, view: CloudFolderView): Set<String> {
        if (here == null) return emptySet()
        val keys = LinkedHashSet<String>()
        view.folders.forEach { keys += folderKey(here.first, RclonePaths.join(here.second, it)) }
        view.videos.filterNot { RcloneArchiveRows.isArchive(it.name) }.forEach { keys += fileKey(it) }
        return keys
    }

    /** The ticked files, from the rows loaded so far and the filtered rows. */
    fun files(state: RcloneDiscoverState): List<IndexHit> =
        (state.view.videos + (state.filterView?.videos ?: emptyList()))
            .distinctBy { fileKey(it) }
            .filter { fileKey(it) in state.selection }

    /** The cards of the ticked rows; a folder missing from [folderCards] is a plain Folder card. */
    fun cards(state: RcloneDiscoverState, here: Pair<String, String>?, folderCards: Map<String, CloudCard>): List<CloudCard> {
        if (here == null) return emptyList()
        val out = ArrayList<CloudCard>()
        files(state).forEach { out += RcloneCloudLibrary.cardForFile(it) }
        (state.view.folders + (state.filterView?.folders ?: emptyList())).distinct().forEach { name ->
            val folder = RclonePaths.join(here.second, name)
            if (folderKey(here.first, folder) in state.selection) {
                out += folderCards[CloudCards.key(here.first, folder)] ?: CloudCards.plainFolder(here.first, folder)
            }
        }
        return out
    }
}

internal enum class CloudBackStep { ClearSelection, FolderUp, Exit }

internal class CloudBackResult(val step: CloudBackStep, val selection: Set<String>, val path: String)

/** What Back does: selection first, then up one folder, then nothing (the screen itself is left). Pure. */
internal object CloudBack {
    fun next(selection: Set<String>, path: String, merged: Set<String> = emptySet()): CloudBackResult = when {
        selection.isNotEmpty() -> CloudBackResult(CloudBackStep.ClearSelection, emptySet(), path)
        path.isNotEmpty() -> CloudBackResult(CloudBackStep.FolderUp, selection, RcloneLoneChild.upFrom(path, merged))
        else -> CloudBackResult(CloudBackStep.Exit, selection, path)
    }
}

/** Where a cloud search looks, from the open folder; and the guard that keeps results inside it. Pure. */
internal object CloudSearchScoping {
    /** The open folder and everything below it; above the remotes (the remote list) every active remote. */
    fun of(scope: String?, path: String): CloudSearchScope =
        RcloneDiscover.resolve(scope, path)?.let { CloudSearchScope(it.first, it.second) } ?: CloudSearchScope(null, "")

    /** True when [path] is [folder] or below it; "Shows" does not match "Shows2". */
    fun under(path: String, folder: String): Boolean {
        val base = folder.trim('/')
        return base.isEmpty() || path == base || path.startsWith("$base/")
    }

    /** Defence in depth: the cards inside [scope] only, whatever the search returned. */
    fun keepUnder(cards: List<CloudCard>, scope: CloudSearchScope): List<CloudCard> =
        cards.filter { (scope.remote == null || it.remote == scope.remote) && under(it.path, scope.folder) }

    /** The Discover path a folder result opens: the remote is the first segment when the scope is every remote. */
    fun discoverPath(scope: String?, remote: String, folder: String): String =
        if (scope != null) folder else RclonePaths.join(remote, folder)
}

internal object CloudCards {
    fun key(remote: String, folder: String): String = "$remote:$folder"

    fun plainFolder(remote: String, folder: String): CloudCard =
        CloudCard(
            id = RcloneCloudIds.folderId(remote, folder),
            kind = CloudCardKind.Folder,
            remote = remote,
            path = folder,
            title = RclonePaths.name(folder),
            year = null,
        )
}

package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibraryWatchedFilter
import com.nuvio.app.features.library.buildCloudProjection
import com.nuvio.app.features.library.buildCloudSections
import com.nuvio.app.features.library.cloudWatchedKeys
import com.nuvio.app.features.library.isLocalOnlyLibraryId
import com.nuvio.app.features.library.syncableToServer
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.rclone.*
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watching.application.WatchingState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The integrated cloud library over a real rclone 1.76.0: fixtures on sim-mut, indexed by the real indexer, then Part A's
 * bodies (RcloneCloudLibrary, RcloneCloudActions, RcloneSelectedDownloadLogic, RcloneCloudSearch) driven through Part B's
 * adapters (sections, projection, card menu host) and Part C's (selection, scoped search, folder cards). The library and
 * watched stores are an in-memory port, since the real ones need the platform storage. Each scenario prints "SCENARIO Ix ok".
 */
class RcloneCloudIntegrationSimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job sim)", SimEnv.configured)
    }

    private val remote = "sim-mut"
    private val none = RcloneBrowseState()
    private val files = listOf(
        "Films/Alpha (2001).mkv", "Films/Beta (2002).mkv",
        "Shows/Show X (2020)/Season 1/Show.X.S01E01.mkv", "Shows/Show X (2020)/Season 1/Show.X.S01E02.mkv",
        "Shows/Show X (2020)/Season 1/Show.X.S01E03.mkv", "Shows/Show X (2020)/Season 2/Show.X.S02E01.mkv",
        "Shows2/Show X Leak.mkv", "Docs/readme.txt",
    )

    /** What the library and watched stores do, over A's items and keys (the real stores need platform storage). */
    private class MemoryStores : CloudActionsPort {
        val library = LinkedHashMap<String, LibraryItem>()
        val watched = LinkedHashSet<String>()

        override fun isInLibrary(card: CloudCard) = card.id in library
        override fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta?) { library[card.id] = card.toLibraryItem(meta) }
        override fun removeFromLibrary(card: CloudCard) { library.remove(card.id) }
        override fun markWatched(card: CloudCard): CloudMarkResult {
            val items = RcloneCloudActions.watchedItems(card)
            items.forEach { watched += watchedItemKeys(it.type, it.id, it.season, it.episode) }
            return CloudMarkResult(items.size, card.episodesTruncated)
        }
        override fun markUnwatched(card: CloudCard): CloudMarkResult {
            val items = RcloneCloudActions.watchedItems(card)
            items.forEach { watched -= watchedItemKeys(it.type, it.id, it.season, it.episode).toSet() }
            return CloudMarkResult(items.size, card.episodesTruncated)
        }
    }

    private class World(val fx: MutFixture, val store: SimIndexStore, val hits: List<IndexHit>, val cards: List<CloudCard>) {
        fun card(kind: CloudCardKind, title: String) = cards.single { it.kind == kind && it.title.startsWith(title) }
    }

    private fun <T> world(block: (World) -> T): T =
        MutFixture("cl-int", files).use { fx ->
            val (store, all) = indexed(remote)
            val hits = all.filter { it.path.startsWith("cl-int/") }
            val cards = RcloneCloudLibrary.build(hits, listOf(remote to fx.path("Docs")), listOf(remote), none)
            block(World(fx, store, hits, cards))
        }

    private fun metaFor(w: World): Map<String, StoredOfflineMeta> = mapOf(
        w.card(CloudCardKind.Movie, "Alpha").id to StoredOfflineMeta("a", "Alpha", "movie", genres = listOf("Drama"), releaseInfo = "2001"),
        w.card(CloudCardKind.Movie, "Beta").id to StoredOfflineMeta("b", "Beta", "movie", genres = listOf("Comedy"), releaseInfo = "2002"),
        w.card(CloudCardKind.Series, "Show X").id to StoredOfflineMeta("s", "Show X", "series", genres = listOf("Drama"), releaseInfo = "2020"),
    )

    private fun host(stores: MemoryStores, downloads: MutableList<CloudDownloadTarget> = ArrayList()) = DefaultRcloneCardActionsHost(
        port = stores,
        watchedOf = { card -> RcloneCloudActions.isWatched(card, emptyList(), stores.watched) },
        metaOf = { null },
        downloader = { downloads += it },
    )

    @Test
    fun i1_gridSectionsAndFiltersOverRealIndexedCards() = world { w ->
        assertEquals(3, w.cards.count { it.kind == CloudCardKind.Movie }, "Alpha, Beta and the loose Show X Leak")
        assertEquals(1, w.cards.count { it.kind == CloudCardKind.Series })
        assertEquals(1, w.cards.count { it.kind == CloudCardKind.Folder })
        val meta = metaFor(w)
        val sections = buildCloudSections(w.cards) { meta[it] }
        assertEquals(listOf("movie", "series", "folder"), sections.map { it.type })
        fun project(type: String? = null, genre: String? = null, year: String? = null) =
            buildCloudProjection(sections, type, LibrarySortOption.DEFAULT, genre, year, LibraryWatchedFilter.ALL) { false }
        assertEquals(mapOf("movie" to 3, "series" to 1, "folder" to 1), project().typeCounts)
        assertEquals(setOf(w.card(CloudCardKind.Series, "Show X").id), project(type = "series").entries.map { it.item.id }.toSet())
        assertEquals(setOf(w.card(CloudCardKind.Folder, "Docs").id), project(type = "folder").entries.map { it.item.id }.toSet())
        assertEquals(
            setOf(w.card(CloudCardKind.Movie, "Alpha").id, w.card(CloudCardKind.Series, "Show X").id),
            project(genre = "Drama").entries.map { it.item.id }.toSet(),
        )
        assertEquals(setOf(w.card(CloudCardKind.Movie, "Beta").id), project(year = "2002").entries.map { it.item.id }.toSet())
        scenario("I1", "5 cards from real rclone (3 movie, 1 series, 1 folder): sections movie/series/folder; type, genre Drama=2 and year 2002=1 filters")
    }

    @Test
    fun i2_addToLibraryAndMarkWatchedThroughTheCardMenuHost() = world { w ->
        val stores = MemoryStores()
        val downloads = ArrayList<CloudDownloadTarget>()
        val host = host(stores, downloads)
        val series = w.card(CloudCardKind.Series, "Show X")
        assertEquals(listOf(CardMenuAction.AddToLibrary, CardMenuAction.MarkWatched, CardMenuAction.Download), RcloneCardMenuLogic.actions(series, host))
        RcloneCardMenuLogic.perform(CardMenuAction.AddToLibrary, series, host)
        val saved = stores.library.getValue(series.id)
        assertEquals("series", saved.type)
        assertTrue(isLocalOnlyLibraryId(series.id) && listOf(saved).syncableToServer().isEmpty(), "a cloud card stays on this device")
        assertEquals(CardMenuAction.RemoveFromLibrary, RcloneCardMenuLogic.actions(series, host).first())
        RcloneCardMenuLogic.perform(CardMenuAction.MarkWatched, series, host)
        assertEquals(4, stores.watched.size / watchedItemKeys("series", series.id, 1, 1).size, "one mark per episode")
        val keys = cloudWatchedKeys(w.cards, stores.watched) { host.isWatched(it) }
        val sections = buildCloudSections(w.cards) { null }
        fun watchedIds(filter: LibraryWatchedFilter) = buildCloudProjection(
            sections, null, LibrarySortOption.DEFAULT, null, null, filter,
        ) { item -> WatchingState.isPosterWatched(keys, item.toMetaPreview()) }.entries.map { it.item.id }.toSet()
        assertEquals(setOf(series.id), watchedIds(LibraryWatchedFilter.WATCHED))
        assertFalse(series.id in watchedIds(LibraryWatchedFilter.UNWATCHED))
        RcloneCardMenuLogic.perform(CardMenuAction.MarkUnwatched, series, host)
        assertTrue(stores.watched.isEmpty())
        RcloneCardMenuLogic.perform(CardMenuAction.Download, series, host)
        val target = assertIs<CloudDownloadTarget.Folder>(downloads.single())
        assertEquals(w.fx.path("Shows/Show X (2020)"), target.folder)
        val folder = w.card(CloudCardKind.Folder, "Docs")
        assertFalse(CardMenuAction.MarkWatched in RcloneCardMenuLogic.actions(folder, host), "a folder has no watched state")
        RcloneCardMenuLogic.perform(CardMenuAction.AddToLibrary, folder, host)
        assertEquals("folder", stores.library.getValue(folder.id).type)
        scenario("I2", "series card: menu add/mark watched (4 episode marks), eye badge + Watched filter agree, unmark clears, Download targets its folder; folder card addable, no watched row")
    }

    @Test
    fun i3_selectedFilesGoToOneDownloadPlan() = world { w ->
        val folder = w.fx.path("Films")
        val films = w.hits.filter { RclonePaths.parent(it.path) == folder }.sortedBy { it.path }
        assertEquals(2, films.size)
        val view = CloudFolderView(emptyList(), films)
        val here = remote to folder
        val one = RcloneDiscoverState(scope = remote, path = folder, view = view, selection = setOf(CloudSelect.fileKey(films[1])))
        assertEquals(listOf(films[1].path), CloudSelect.files(one).map { it.path })
        val plan = RcloneSelectedDownloadLogic.select(CloudSelect.files(one), emptySet())
        assertEquals(1, plan.count)
        assertEquals(films[1].size, plan.totalBytes)
        val card = CloudSelect.cards(one, here, emptyMap()).single()
        assertEquals(CloudCardKind.Movie, card.kind)
        val target = assertIs<CloudDownloadTarget.Files>(cloudDownloadTarget(card))
        assertEquals(listOf(films[1].path), target.hits.map { it.path })
        val all = CloudSelect.all(here, view)
        assertEquals(2, all.size)
        val everything = RcloneDiscoverState(scope = remote, path = folder, view = view, selection = all)
        assertEquals(2, RcloneSelectedDownloadLogic.select(CloudSelect.files(everything), emptySet()).count)
        val queued = RcloneSelectedDownloadLogic.select(CloudSelect.files(everything), setOf(RclonePaths.videoId(remote, films[0].path)))
        assertEquals(listOf(films[1].path), queued.files.map { it.path })
        assertEquals(1, queued.skipped)
        scenario("I3", "tick 1 of 2 films: plan of 1 file with its size, card is a Movie whose Download target is that file; select all = 2 files; one already queued is skipped (1 left)")
    }

    @Test
    fun i4_searchIsScopedToTheOpenFolder() = world { w ->
        val source = SimSearchSource(w.store, listOf(remote))
        val scope = CloudSearchScoping.of(null, "$remote/${w.fx.path("Shows")}")
        assertEquals(CloudSearchScope(remote, w.fx.path("Shows")), scope)
        val inShows = CloudSearchScoping.keepUnder(runBlocking { RcloneCloudSearch.run(scope, "show", source) }.cards, scope)
        val episodes = filesOf(inShows)
        assertEquals(4, episodes.size)
        assertTrue(episodes.all { it.startsWith(w.fx.path("Shows") + "/") }, "Shows2 is not reached by the prefix Shows: $episodes")
        val everywhere = CloudSearchScoping.of(null, "")
        assertEquals(CloudSearchScope(null, ""), everywhere)
        val all = filesOf(runBlocking { RcloneCloudSearch.run(CloudSearchScope(remote, w.fx.path("")), "show", source) }.cards)
        assertTrue(w.fx.path("Shows2/Show X Leak.mkv") in all)
        assertTrue(source.liveCalls.isEmpty(), "indexed: no live call")
        scenario("I4", "search show inside Shows = 4 episodes, none from Shows2; over the whole fixture it finds Shows2 too; 0 live calls")
    }

    @Test
    fun i5_aSeriesFolderIsOneCardWhetherBuiltFromTheIndexOrOpenedAsAFolder() = world { w ->
        val series = w.card(CloudCardKind.Series, "Show X")
        assertEquals(4, series.episodeCount)
        assertEquals(2, series.seasonCount)
        val children: suspend (String) -> IndexChildren = { w.store.children(remote, it, 100_000) }
        val opened = runBlocking { RcloneCloudLibrary.cardForFolder(remote, w.fx.path("Shows/Show X (2020)"), children, none) }
        assertEquals(CloudCardKind.Series, opened.kind)
        assertEquals(series.id, opened.id, "the library grid and the folder browser agree on the card")
        val films = runBlocking { RcloneCloudLibrary.cardForFolder(remote, w.fx.path("Films"), children, none) }
        assertEquals(CloudCardKind.Folder, films.kind, "two loose films are not a series")
        val docs = runBlocking { RcloneCloudLibrary.cardForFolder(remote, w.fx.path("Docs"), children, none) }
        assertEquals(CloudCards.plainFolder(remote, w.fx.path("Docs")).id, docs.id)
        assertEquals(CloudCardKind.Folder, docs.kind)
        scenario("I5", "Show X (2020): one series card (4 episodes, 2 seasons) from build and from cardForFolder with the same id; Films and Docs stay folder cards")
    }
}

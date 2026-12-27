package com.nuvio.app.features.library

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.rclone.CloudCard
import com.nuvio.app.features.rclone.CloudCardKind
import com.nuvio.app.features.rclone.RcloneCloudIds
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RclonePlaylistRefs
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watching.application.WatchingState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryCloudContentTest {
    private val heatId = RcloneItemRef("r", "Movies/Heat (1995).mkv").encode()
    private val alienId = RcloneItemRef("r", "Movies/Alien (1979).mkv").encode()
    private val darkId = RclonePlaylistRefs.seriesRef("r", "dark").encode()
    private val docsId = RcloneCloudIds.folderId("r", "Docs")

    private val heat = CloudCard(heatId, CloudCardKind.Movie, "r", "Movies/Heat (1995).mkv", "Heat", 1995, rank = 0)
    private val alien = CloudCard(alienId, CloudCardKind.Movie, "r", "Movies/Alien (1979).mkv", "Alien", 1979, rank = 1)
    private val dark = CloudCard(darkId, CloudCardKind.Series, "r", "Shows/Dark/S01E01.mkv", "Dark", 2017, rank = 2)
    private val docs = CloudCard(docsId, CloudCardKind.Folder, "r", "Docs", "Docs", null, rank = 3)
    private val cards = listOf(docs, dark, alien, heat)

    private val meta = mapOf(
        heatId to StoredOfflineMeta(showId = heatId, title = "Heat", type = "movie", poster = "p-heat", genres = listOf("Crime", "Drama"), releaseInfo = "1995"),
        alienId to StoredOfflineMeta(showId = alienId, title = "Alien", type = "movie", genres = listOf("Horror", "SciFi"), releaseInfo = "1979"),
        darkId to StoredOfflineMeta(showId = darkId, title = "Dark", type = "series", genres = listOf("Drama"), releaseInfo = "2017"),
    )

    private fun sections(withMeta: Boolean = true) = buildCloudSections(cards) { id -> if (withMeta) meta[id] else null }

    private fun project(
        type: String? = null,
        sort: LibrarySortOption = LibrarySortOption.DEFAULT,
        genre: String? = null,
        year: String? = null,
        watched: LibraryWatchedFilter = LibraryWatchedFilter.ALL,
        isWatched: (LibraryItem) -> Boolean = { false },
        withMeta: Boolean = true,
    ) = buildCloudProjection(sections(withMeta), type, sort, genre, year, watched, isWatched)

    private fun LibraryVerticalProjection.ids() = entries.map { it.item.id }

    // Section building

    @Test
    fun sectionsGroupByKindInMovieSeriesFolderOrder() {
        val built = sections()
        assertEquals(listOf("movie", "series", "folder"), built.map { it.type })
        assertEquals(listOf(heatId, alienId), built[0].items.map { it.id })
        assertEquals(listOf(darkId), built[1].items.map { it.id })
        assertEquals(listOf(docsId), built[2].items.map { it.id })
    }

    @Test
    fun metadataFillsTheCardAndItsAbsenceKeepsTheParsedName() {
        val withMeta = sections().flatMap { it.items }.associateBy { it.id }
        assertEquals("p-heat", withMeta.getValue(heatId).poster)
        assertEquals(listOf("Crime", "Drama"), withMeta.getValue(heatId).genres)
        val bare = sections(withMeta = false).flatMap { it.items }.associateBy { it.id }
        assertEquals("Heat", bare.getValue(heatId).name)
        assertEquals("1995", bare.getValue(heatId).releaseInfo)
        assertEquals(null, bare.getValue(heatId).poster)
        assertEquals(emptyList(), bare.getValue(heatId).genres)
    }

    @Test
    fun noCardsGiveNoSectionsAndDuplicateIdsShowOnce() {
        assertEquals(emptyList(), buildCloudSections(emptyList()) { null })
        val twice = buildCloudSections(listOf(heat, heat)) { null }
        assertEquals(1, twice.single().items.size)
    }

    // Types

    @Test
    fun typesListMoviesSeriesFoldersWithCounts() {
        val projection = project()
        assertEquals(listOf("movie", "series", "folder"), projection.availableTypes)
        assertEquals(4, projection.allTypesCount)
        assertEquals(mapOf("movie" to 2, "series" to 1, "folder" to 1), projection.typeCounts)
    }

    @Test
    fun typeFilterKeepsOnlyThatKind() {
        assertEquals(listOf(heatId, alienId), project(type = "movie").ids())
        assertEquals(listOf(darkId), project(type = "series").ids())
        assertEquals(listOf(docsId), project(type = "folder").ids())
        // A type no card has (left over from another tab) is ignored.
        assertEquals(4, project(type = "anime").entries.size)
    }

    // Sort

    @Test
    fun defaultSortIsRecentlyAddedByRank() {
        assertEquals(listOf(heatId, alienId, darkId, docsId), project().ids())
        assertEquals(project().ids(), project(sort = LibrarySortOption.ADDED_DESC).ids())
        assertEquals(listOf(docsId, darkId, alienId, heatId), project(sort = LibrarySortOption.ADDED_ASC).ids())
    }

    @Test
    fun titleAndReleaseSorts() {
        assertEquals(listOf(alienId, darkId, docsId, heatId), project(sort = LibrarySortOption.TITLE_ASC).ids())
        assertEquals(listOf(heatId, docsId, darkId, alienId), project(sort = LibrarySortOption.TITLE_DESC).ids())
        // Like Downloaded, a local source offers no release-date sort: it falls back to Recently Added.
        assertTrue(LibrarySortOption.RELEASED_DESC !in availableLibrarySortOptions(LibrarySourceMode.LOCAL))
        assertEquals(project().ids(), project(sort = LibrarySortOption.RELEASED_DESC).ids())
    }

    // Genre and year

    @Test
    fun genreOptionsComeFromEnrichedCardsOnly() {
        assertEquals(emptyList(), project(withMeta = false).availableGenres)
        val genres = project().availableGenres
        assertEquals(listOf("Crime", "Drama", "Horror", "SciFi"), genres.map { it.key })
        assertEquals(2, genres.first { it.key == "Drama" }.count)
    }

    @Test
    fun genreFilterKeepsMatchingCardsAndNarrowsTheYears() {
        val projection = project(genre = "Drama")
        assertEquals(listOf(heatId, darkId), projection.ids())
        assertEquals(listOf("2017", "1995"), projection.availableYears.map { it.key })
    }

    @Test
    fun yearFilterKeepsThatYear() {
        assertEquals(listOf("2017", "1995", "1979"), project().availableYears.map { it.key })
        assertEquals(listOf(darkId), project(year = "2017").ids())
        assertEquals(listOf(alienId), project(year = "1979").ids())
        assertEquals(listOf("Horror", "SciFi"), project(year = "1979").availableGenres.map { it.key })
    }

    // Watched filter and the eye badge

    private val watchedIds = setOf(heatId, darkId)

    private fun badgeKeys(base: Set<String> = emptySet()) = cloudWatchedKeys(cards, base) { it.id in watchedIds }

    private fun isBadged(card: CloudCard, keys: Set<String>) =
        WatchingState.isPosterWatched(keys, card.toLibraryItemForBadge().toMetaPreview())

    private fun CloudCard.toLibraryItemForBadge() = sections(withMeta = false).flatMap { it.items }.first { it.id == id }

    @Test
    fun eyeBadgeShowsOnWatchedCardsOnly() {
        val keys = badgeKeys()
        assertTrue(isBadged(heat, keys))
        assertTrue(isBadged(dark, keys))
        assertFalse(isBadged(alien, keys))
        assertFalse(isBadged(docs, keys))
    }

    @Test
    fun aFolderCardNeverGetsTheBadgeEvenIfAskedWatched() {
        val keys = cloudWatchedKeys(cards, emptySet()) { true }
        assertFalse(isBadged(docs, keys))
        assertTrue(isBadged(alien, keys))
        assertTrue(watchedItemKeys("folder", docsId).none { it in keys })
    }

    @Test
    fun storeKeysSurviveAndUnchangedStateReturnsTheSameSet() {
        val base = setOf("movie:other")
        assertTrue("movie:other" in badgeKeys(base))
        val none = cloudWatchedKeys(cards, base) { false }
        assertEquals(base, none)
    }

    @Test
    fun watchedFilterAgreesWithTheBadge() {
        val keys = badgeKeys()
        val isWatched: (LibraryItem) -> Boolean = { item -> WatchingState.isPosterWatched(keys, item.toMetaPreview()) }
        assertEquals(listOf(heatId, darkId), project(watched = LibraryWatchedFilter.WATCHED, isWatched = isWatched).ids())
        assertEquals(listOf(alienId, docsId), project(watched = LibraryWatchedFilter.UNWATCHED, isWatched = isWatched).ids())
        assertEquals(4, project(watched = LibraryWatchedFilter.ALL, isWatched = isWatched).entries.size)
    }

    // Metadata feed

    @Test
    fun visibleCardIdsAreTheRowsOnScreenPlusOneRowEachSide() {
        val entries = (0 until 20).map { "movie" to "id$it" }
        val visible = listOf(cloudRowKey("movie", "id6"), cloudRowKey("movie", "id9"), "other-key")
        // 3 columns: rows are 0-2, 3-5, 6-8, 9-11, 12-14, ... visible rows 2 and 3, lookahead 1 -> rows 1..4.
        assertEquals((3..14).map { "id$it" }, cloudVisibleCardIds(entries, 3, visible))
        assertEquals((6..11).map { "id$it" }, cloudVisibleCardIds(entries, 3, visible, lookahead = 0))
    }

    @Test
    fun visibleCardIdsStayInRangeAndEmptyWhenNothingMatches() {
        val entries = (0 until 5).map { "movie" to "id$it" }
        assertEquals((0..4).map { "id$it" }, cloudVisibleCardIds(entries, 3, listOf(cloudRowKey("movie", "id0")), lookahead = 5))
        assertEquals(emptyList(), cloudVisibleCardIds(entries, 3, listOf("x")))
        assertEquals(emptyList(), cloudVisibleCardIds(emptyList(), 3, listOf(cloudRowKey("movie", "id0"))))
        assertEquals(emptyList(), cloudVisibleCardIds(entries, 0, listOf(cloudRowKey("movie", "id0"))))
    }
}

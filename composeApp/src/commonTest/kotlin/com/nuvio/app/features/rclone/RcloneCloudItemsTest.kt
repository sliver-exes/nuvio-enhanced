package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private fun hit(remote: String, path: String, size: Long = 1000L) = RcloneLiveLogic.hitFor(remote, path, size)

private val none = RcloneBrowseState()

class RcloneCloudItemsTest {
    @Test
    fun aShowOfSeasonFoldersIsOneSeriesCardWithAllItsEpisodes() {
        val hits = listOf(
            hit("r", "Show (2020)/Season 1/Show.S01E01.mkv"), hit("r", "Show (2020)/Season 1/Show.S01E02.mkv"),
            hit("r", "Show (2020)/Season 1/Show.S01E03.mkv"), hit("r", "Show (2020)/Season 2/Show.S02E01.mkv"),
            hit("r", "Show (2020)/Season 2/Show.S02E02.mkv"),
        )
        val cards = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), none)
        assertEquals(1, cards.size)
        val card = cards.single()
        assertEquals(CloudCardKind.Series, card.kind)
        assertEquals(RclonePlaylistRefs.folderRef("r", "Show (2020)", null, hinted = true).encode(), card.id)
        assertEquals(5, card.episodeCount)
        assertEquals(2, card.seasonCount)
        assertEquals(2020, card.year)
        assertTrue(card.title.startsWith("Show"))
        assertEquals(listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2), card.episodes.map { it.season to it.episode })
    }

    @Test
    fun idsDoNotDependOnTheOrderOfTheRows() {
        val hits = listOf(
            hit("r", "Show (2020)/Season 1/Show.S01E01.mkv"), hit("r", "Show (2020)/Season 2/Show.S02E01.mkv"),
            hit("r", "Films/Alpha (2001).mkv"), hit("r", "Loose.S01E01.mkv"), hit("r", "Loose.S01E02.mkv"),
        )
        val a = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), none).map { it.id }.toSet()
        val b = RcloneCloudLibrary.build(hits.reversed(), emptyList(), listOf("r"), none).map { it.id }.toSet()
        assertEquals(a, b)
        assertEquals(3, a.size)
    }

    @Test
    fun seasonFoldersNumberEpisodeNamesLikeThePlaylistDoes() {
        val hits = listOf(
            hit("r", "Show B/Season 1/Episode 01.mkv"), hit("r", "Show B/Season 1/Episode 02.mkv"), hit("r", "Show B/Season 2/Episode 01.mkv"),
        )
        val card = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), none).single()
        assertEquals(CloudCardKind.Series, card.kind)
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), card.episodes.map { it.season to it.episode })
    }

    @Test
    fun looseFilmsAreMovieCardsAndAFolderWithoutVideosIsAFolderCard() {
        val hits = listOf(hit("r", "Films/Alpha (2001).mkv"), hit("r", "Films/Beta (2002).mkv"), hit("r", "Films/Gamma (2003).mkv"))
        val cards = RcloneCloudLibrary.build(hits, listOf("r" to "Docs"), listOf("r"), none)
        assertEquals(3, cards.count { it.kind == CloudCardKind.Movie })
        val docs = cards.single { it.kind == CloudCardKind.Folder }
        assertEquals(RcloneCloudIds.folderId("r", "Docs"), docs.id)
        assertTrue(docs.opensFolder)
        assertFalse(docs.supportsWatched)
        assertNull(docs.pageType)
        val alpha = cards.single { it.title.startsWith("Alpha") }
        assertEquals(RcloneItemRef("r", "Films/Alpha (2001).mkv").encode(), alpha.id)
        assertEquals(2001, alpha.year)
    }

    @Test
    fun aFolderWithASeriesBelowItIsNotAFolderCard() {
        val hits = listOf(hit("r", "Shows/Show (2020)/Season 1/Show.S01E01.mkv"))
        val cards = RcloneCloudLibrary.build(hits, listOf("r" to "Shows", "r" to "Shows/Show (2020)", "r" to "Other"), listOf("r"), none)
        assertEquals(listOf(CloudCardKind.Series, CloudCardKind.Folder), cards.map { it.kind }.sortedBy { it.ordinal })
        assertEquals("Other", cards.single { it.kind == CloudCardKind.Folder }.path)
    }

    @Test
    fun excludedFoldersAndSwitchedOffRemotesGiveNoCards() {
        val hits = listOf(hit("r", "Films/Alpha (2001).mkv"), hit("r", "Private/Beta (2002).mkv"), hit("off", "Films/Gamma (2003).mkv"))
        val prefs = RcloneBrowseState(exclude = mapOf("r" to listOf("Private")))
        val cards = RcloneCloudLibrary.build(hits, listOf("r" to "Private"), listOf("r"), prefs)
        assertEquals(listOf("Alpha"), cards.map { it.title.substringBefore(" (") })
    }

    @Test
    fun theSameFileUnderACombineAndItsUpstreamShowsOnce() {
        val hits = listOf(hit("combine", "Movies/Alpha (2001).mkv", 500), hit("up2", "Alpha (2001).mkv", 500))
        val cards = RcloneCloudLibrary.build(hits, emptyList(), listOf("combine", "up2"), none)
        assertEquals(1, cards.size)
        assertEquals("combine", cards.single().remote)
    }

    @Test
    fun aHintedCollectionGivesOneSeriesCardPerShowNumberedByTheHint() {
        val prefs = RcloneBrowseState(hints = mapOf("r" to mapOf("Anime" to FolderHint.Anime)))
        val hits = listOf(
            hit("r", "Anime/Naruto/05 Pilot.mkv"), hit("r", "Anime/Naruto/06 Second.mkv"),
            hit("r", "Anime/Bleach/Season 2/01 Start.mkv"),
        )
        val cards = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), prefs).sortedBy { it.title }
        assertEquals(listOf("Bleach", "Naruto"), cards.map { it.title })
        assertEquals(listOf(1 to 5, 1 to 6), cards[1].episodes.map { it.season to it.episode })
        assertEquals(listOf(2 to 1), cards[0].episodes.map { it.season to it.episode })
    }

    @Test
    fun threeEpisodesOfOneTitleInAFolderAreAFolderSeriesTwoAreATitleSeries() {
        val three = (1..3).map { hit("r", "Loose/Gamma.S01E0$it.mkv") }
        val c3 = RcloneCloudLibrary.build(three, emptyList(), listOf("r"), none).single()
        assertEquals(RclonePlaylistRefs.folderRef("r", "Loose", null, hinted = true).encode(), c3.id)
        val two = three.take(2)
        val c2 = RcloneCloudLibrary.build(two, emptyList(), listOf("r"), none).single()
        assertEquals(RclonePlaylistRefs.seriesRef("r", RcloneNameParser.normalizeTitle("Gamma")).encode(), c2.id)
        assertEquals(2, c2.episodeCount)
    }

    @Test
    fun theRankIsTheIndexOrderAndSortsTheCards() {
        val hits = listOf(hit("r", "Films/Zed (2001).mkv"), hit("r", "Films/Alpha (2002).mkv"))
        val cards = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), none)
        assertEquals(listOf("Zed", "Alpha"), cards.map { it.title })
        assertEquals(listOf(0, 1), cards.map { it.rank })
    }

    @Test
    fun theLibraryItemCarriesTheMetadataAndSortsNewestFirst() {
        val hits = listOf(hit("r", "Films/Zed (2001).mkv"), hit("r", "Films/Alpha (2002).mkv"))
        val (newest, older) = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), none)
        val meta = com.nuvio.app.features.downloads.StoredOfflineMeta(
            showId = newest.id, title = "Zed Reloaded", type = "movie", poster = "p.jpg", genres = listOf("Drama"), releaseInfo = "2001",
        )
        val item = newest.toLibraryItem(meta)
        assertEquals(newest.id, item.id)
        assertEquals("movie", item.type)
        assertEquals("Zed Reloaded", item.name)
        assertEquals("p.jpg", item.poster)
        assertEquals(listOf("Drama"), item.genres)
        assertNull(item.imdbId)
        assertNull(item.tmdbId)
        assertNull(item.traktId)
        val plain = older.toLibraryItem()
        assertEquals("Alpha", plain.name)
        assertEquals("2002", plain.releaseInfo)
        assertTrue(item.savedAtEpochMs > plain.savedAtEpochMs)
        assertEquals(1234L, older.let { CloudCard(it.id, it.kind, it.remote, it.path, it.title, it.year, addedAtEpochMs = 1234L) }.toLibraryItem().savedAtEpochMs)
    }

    @Test
    fun folderIdsRoundTripWithUnicodeAndSeparatorsAndAreNeverPlaylists() {
        val path = "Ünï cödé/ça va: 100% ?#& deep/a/b/c/d/e/f/g/h/i"
        val id = RcloneCloudIds.folderId("my:remote", path)
        assertEquals("my:remote" to path, RcloneCloudIds.parseFolder(id))
        assertTrue(RcloneCloudIds.isFolderId(id))
        assertFalse(RcloneCloudIds.isFolderId(RcloneItemRef("r", "a.mkv").encode()))
        assertNull(RclonePlaylistRefs.parse(RcloneItemRef.parse(id)!!))
        assertEquals("" , RcloneCloudIds.parseFolder(RcloneCloudIds.folderId("r", ""))!!.second)
        assertTrue(RcloneCloudLibrary.isCloudCardId(id))
        assertFalse(RcloneCloudLibrary.isCloudCardId("tt0133093"))
    }

    @Test
    fun detectFollowsTheThreeRulesInOrder() {
        val ep = (1..3).map { hit("r", "S/Gamma.S01E0$it.mkv") }
        val plain = listOf(hit("r", "S/Film (2000).mkv"))
        assertEquals(RcloneSeriesFolder.Why.Hint, RcloneSeriesFolder.detect("S", emptyList(), plain, FolderHint.Series))
        assertNull(RcloneSeriesFolder.detect("S", listOf("Other show"), plain, FolderHint.Series))
        assertEquals(RcloneSeriesFolder.Why.SeasonFolders, RcloneSeriesFolder.detect("S", listOf("Season 1"), plain, null))
        assertEquals(RcloneSeriesFolder.Why.EpisodeFiles, RcloneSeriesFolder.detect("S", emptyList(), ep, null))
        assertNull(RcloneSeriesFolder.detect("S", emptyList(), ep.take(2), null))
        assertNull(RcloneSeriesFolder.detect("S", listOf("Extras"), plain, null))
        assertNull(RcloneSeriesFolder.detect("S", listOf("Season 1"), emptyList(), null))
    }

    @Test
    fun aBrowsedFolderBecomesASeriesCardOrAFolderCard() = runTest {
        val tree = mapOf(
            "Show" to IndexChildren(listOf("Season 1"), emptyList()),
            "Show/Season 1" to IndexChildren(emptyList(), listOf(hit("r", "Show/Season 1/Show.S01E01.mkv"), hit("r", "Show/Season 1/Show.S01E02.mkv"))),
            "Docs" to IndexChildren(emptyList(), emptyList()),
        )
        val read: suspend (String) -> IndexChildren = { tree[it] ?: IndexChildren(emptyList(), emptyList()) }
        val series = RcloneCloudLibrary.cardForFolder("r", "Show", read, none)
        assertEquals(CloudCardKind.Series, series.kind)
        assertEquals(2, series.episodeCount)
        assertEquals(RclonePlaylistRefs.folderRef("r", "Show", null, hinted = true).encode(), series.id)
        val folder = RcloneCloudLibrary.cardForFolder("r", "Docs", read, none)
        assertEquals(CloudCardKind.Folder, folder.kind)
        assertNotNull(RcloneCloudIds.parseFolder(folder.id))
    }

    @Test
    fun anEpisodeFileIsTheSeriesCardOfItsTitleAndAFilmIsAMovieCard() {
        val ep = RcloneCloudLibrary.cardForFile(hit("r", "x/Gamma.S02E05.mkv"))
        assertEquals(CloudCardKind.Series, ep.kind)
        assertEquals(listOf(2 to 5), ep.episodes.map { it.season to it.episode })
        val film = RcloneCloudLibrary.cardForFile(hit("r", "x/Alpha (2001).mkv"), rank = 3)
        assertEquals(CloudCardKind.Movie, film.kind)
        assertEquals(3, film.rank)
    }

    @Test
    fun aFileNamedByItsFolderTakesTheFolderTitle() {
        val card = RcloneCloudLibrary.build(listOf(hit("r", "Heat (1995)/01.mkv")), emptyList(), listOf("r"), none).single()
        assertEquals(1995, card.year)
        assertTrue(card.title.startsWith("Heat"))
    }
}

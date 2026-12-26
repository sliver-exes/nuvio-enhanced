package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private fun hit(
    path: String,
    size: Long = 4_000_000_000L,
    remote: String = "gd",
    year: Int? = null,
    badges: String? = null,
): IndexHit {
    val name = RclonePaths.name(path)
    val parsed = RcloneNameParser.parse(name)
    return IndexHit(
        remote = remote,
        path = path,
        name = name,
        size = size,
        title = parsed.title,
        year = year ?: parsed.year,
        season = parsed.season,
        episode = parsed.episode,
        badges = badges ?: parsed.badges.joinToString(","),
    )
}

class RcloneSearchFilterTest {
    private val uhdHdr = hit("Films/Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv", size = 20L * 1024 * 1024 * 1024)
    private val fhd = hit("Films/Heat.1995.1080p.BluRay.x264-GRP.mkv", size = 8L * 1024 * 1024 * 1024)

    @Test
    fun noChipsKeepsEverything() {
        assertTrue(IndexFilter().matches(uhdHdr))
        assertTrue(IndexFilter().matches(fhd))
    }

    @Test
    fun chipsOfOneGroupAreAlternativesAndGroupsCombine() {
        val resolution = IndexFilter(setOf(FilterChip.Uhd, FilterChip.Fhd))
        assertTrue(resolution.matches(uhdHdr))
        assertTrue(resolution.matches(fhd))
        val both = resolution.toggle(FilterChip.Hdr)
        assertTrue(both.matches(uhdHdr))
        assertFalse(both.matches(fhd))
    }

    @Test
    fun codecYearAndSizeChips() {
        assertTrue(IndexFilter(setOf(FilterChip.Hevc)).matches(uhdHdr))
        assertFalse(IndexFilter(setOf(FilterChip.Hevc)).matches(fhd))
        assertTrue(IndexFilter(setOf(FilterChip.H264)).matches(fhd))
        assertTrue(IndexFilter(setOf(FilterChip.Y2020s)).matches(uhdHdr))
        assertTrue(IndexFilter(setOf(FilterChip.YOlder)).matches(fhd))
        assertFalse(IndexFilter(setOf(FilterChip.Y2010s)).matches(fhd))
        assertTrue(IndexFilter(setOf(FilterChip.Big)).matches(uhdHdr))
        assertFalse(IndexFilter(setOf(FilterChip.Big)).matches(fhd))
    }

    @Test
    fun aYearChipDropsFilesWithoutAYear() {
        val noYear = hit("Films/Some.Film.1080p.mkv")
        assertNull(noYear.year)
        assertFalse(IndexFilter(setOf(FilterChip.Y2020s)).matches(noYear))
    }

    @Test
    fun badgesReadWithCommasOrSpaces() {
        assertEquals(setOf("2160p", "HDR"), IndexFilter.badgeSet("2160p HDR"))
        assertEquals(setOf("2160p", "HDR"), IndexFilter.badgeSet("2160p,HDR"))
        assertTrue(IndexFilter(setOf(FilterChip.Hdr)).matches(hit("a/x.mkv", badges = "DV")))
    }

    @Test
    fun toggleTwiceClearsTheChip() {
        assertTrue(IndexFilter().toggle(FilterChip.Hdr).toggle(FilterChip.Hdr).isEmpty)
    }
}

class RcloneExcludeTest {
    @Test
    fun aFolderAndEverythingBelowItIsExcluded() {
        val excluded = listOf("Games", "Media/rec")
        assertTrue(RcloneExclude.isExcluded("Games", excluded))
        assertTrue(RcloneExclude.isExcluded("Games/x/y.mkv", excluded))
        assertTrue(RcloneExclude.isExcluded("Media/rec/a.mkv", excluded))
        assertFalse(RcloneExclude.isExcluded("Games2/a.mkv", excluded))
        assertFalse(RcloneExclude.isExcluded("Media/recent/a.mkv", excluded))
        assertFalse(RcloneExclude.isExcluded("Media/a.mkv", excluded))
        assertFalse(RcloneExclude.isExcluded("a.mkv", emptyList()))
    }

    @Test
    fun prefsAddAndRestoreAFolderPerRemote() {
        val state = RcloneBrowseState().withExcluded("gd", "Games", true).withExcluded("gd", "Games", true).withExcluded("sf", "rec", true)
        assertEquals(listOf("Games"), state.excluded("gd"))
        assertEquals(listOf("rec"), state.excluded("sf"))
        val restored = state.withExcluded("gd", "Games", false)
        assertEquals(emptyList(), restored.excluded("gd"))
        assertFalse("gd" in restored.exclude)
    }
}

class RcloneHintsTest {
    @Test
    fun theNearestHintedAncestorWins() {
        val hints = mapOf("Shows" to FolderHint.Series, "Shows/Cartoons" to FolderHint.Anime)
        assertEquals(FolderHint.Series, RcloneHints.effective(hints, "Shows/Drama"))
        assertEquals(FolderHint.Anime, RcloneHints.effective(hints, "Shows/Cartoons/Naruto"))
        assertEquals(FolderHint.Series, RcloneHints.effective(hints, "Shows"))
        assertNull(RcloneHints.effective(hints, "Films"))
        assertNull(RcloneHints.effective(emptyMap(), "Shows"))
    }

    @Test
    fun seriesHintReadsLooseEpisodeNumbers() {
        val row = RcloneHints.adjust(hit("Shows/Dark/Season 2/Dark E05 1080p.mkv"), FolderHint.Series)
        assertEquals(2, row.season)
        assertEquals(5, row.episode)
        val plain = RcloneHints.adjust(hit("Shows/Dark/07 Pilot.mkv"), FolderHint.Series)
        assertEquals(1, plain.season)
        assertEquals(7, plain.episode)
    }

    @Test
    fun aNameThatAlreadyParsedKeepsItsEpisodeAndGetsSeasonOneWhenAnimeStyle() {
        val named = hit("Anime/Show/[Grp] Show - 05 [1080p].mkv")
        assertEquals(5, named.episode)
        val adjusted = RcloneHints.adjust(named, FolderHint.Anime)
        assertEquals(5, adjusted.episode)
        assertEquals(1, adjusted.season)
        val regular = hit("Shows/A/A.S03E04.mkv")
        assertEquals(3, RcloneHints.adjust(regular, FolderHint.Series).season)
    }

    @Test
    fun moviesHintClearsEpisodeNumbersAndOtherLeavesTheRowAlone() {
        val episodic = hit("Films/Doc.S01E02.mkv")
        val film = RcloneHints.adjust(episodic, FolderHint.Movies)
        assertNull(film.season)
        assertNull(film.episode)
        assertEquals(episodic.episode, RcloneHints.adjust(episodic, FolderHint.Other).episode)
        assertEquals(episodic.episode, RcloneHints.adjust(episodic, null).episode)
    }

    @Test
    fun hintsRoundTripThroughTheFile() {
        val state = RcloneBrowseState(titlesView = true)
            .withHint("gd", "Shows", FolderHint.Series)
            .withHint("gd", "Anime", FolderHint.Anime)
            .withExcluded("gd", "Games", true)
        val back = RcloneBrowseCodec.decode(RcloneBrowseCodec.encode(state))
        assertEquals(state, back)
        assertEquals(RcloneBrowseState(), RcloneBrowseCodec.decode("not json"))
        assertEquals(RcloneBrowseState(), RcloneBrowseCodec.decode(null))
        assertNull(state.withHint("gd", "Shows", null).hintsOf("gd")["Shows"])
    }

    @Test
    fun hintedFoldersFeedTheirDiscoverType() {
        val hints = mapOf(
            "gd" to mapOf("Shows" to FolderHint.Series, "Shows/Kids" to FolderHint.Series, "Films" to FolderHint.Movies),
            "sf" to mapOf("Anime" to FolderHint.Series),
        )
        val series = RcloneHintFeed.foldersFor(hints, FolderHint.Series)
        assertEquals(listOf("gd" to "Shows", "gd" to "Shows/Kids", "sf" to "Anime"), series)
        assertEquals(listOf("gd" to "Shows", "sf" to "Anime"), RcloneHintFeed.topLevel(series))
        assertEquals("movie", FolderHint.Movies.discoverType)
        assertNull(FolderHint.Other.discoverType)
    }
}

class RcloneTitlesTest {
    private val rows = listOf(
        hit("TV/Dark/Dark.S01E02.1080p.mkv"),
        hit("TV/Dark/Dark.S01E01.1080p.mkv"),
        hit("TV/Dark/Dark.S02E01.1080p.mkv"),
        hit("TV/Dark/Dark.S01E01.2160p.mkv"),
        hit("Films/Heat.1995.1080p.mkv"),
        hit("Films/Alien.1979.1080p.mkv"),
        hit("TV2/Dark/Dark.S01E01.1080p.mkv", remote = "other"),
    )

    @Test
    fun moviesAndSeriesAreSplitAndSorted() {
        val view = RcloneTitles.group(rows)
        assertEquals(listOf("Alien", "Heat"), view.movies.map { it.title })
        assertEquals(2, view.series.size)
        assertEquals(listOf("gd", "other"), view.series.map { it.remote })
    }

    @Test
    fun aSeriesGroupsBySeasonAndKeepsTheBetterCopy() {
        val dark = RcloneTitles.group(rows).series.first { it.remote == "gd" }
        assertEquals(listOf(1, 2), dark.seasons.map { it.first })
        assertEquals(listOf(1, 2), dark.seasons[0].second.map { it.episode })
        assertEquals(3, dark.episodeCount)
        assertEquals("TV/Dark/Dark.S01E01.2160p.mkv", dark.seasons[0].second[0].hit.path)
        assertEquals("dark", dark.key)
    }

    @Test
    fun nextEpisodeFollowsIndexOrderAcrossSeasons() {
        val dark = RcloneTitles.group(rows).series.first { it.remote == "gd" }
        val after11 = RcloneTitles.next(dark, 1, 1)!!
        assertEquals(1 to 2, after11.season to after11.episode)
        val after12 = RcloneTitles.next(dark, 1, 2)!!
        assertEquals(2 to 1, after12.season to after12.episode)
        assertNull(RcloneTitles.next(dark, 2, 1))
        assertNull(RcloneTitles.next(dark, 9, 9))
    }

    @Test
    fun seasonLessNamesCountAsSeasonOne() {
        val group = RcloneTitles.group(listOf(hit("A/Show - 02 [1080p].mkv"), hit("A/Show - 01 [1080p].mkv"))).series.single()
        assertEquals(listOf(1 to 1, 1 to 2), group.episodes.map { it.season to it.episode })
        assertTrue(RcloneTitles.opensAsSeries(group))
    }

    @Test
    fun aGroupBuiltFromAHintDoesNotOpenAsASeries() {
        val adjusted = RcloneHints.adjust(hit("Shows/Dark/Season 1/04 Alone.mkv"), FolderHint.Series)
        val group = RcloneTitles.group(listOf(adjusted)).series.single()
        assertFalse(RcloneTitles.opensAsSeries(group))
    }
}

class RclonePlaylistTest {
    @Test
    fun playlistIdsRoundTripThroughTheItemId() {
        val series = RclonePlaylistRefs.seriesRef("my drop", "the office")
        val parsedSeries = RcloneItemRef.parse(series.encode())!!
        assertEquals(RclonePlaylistRef.Series("my drop", "the office"), RclonePlaylistRefs.parse(parsedSeries))

        val ordered = RcloneItemRef.parse(RclonePlaylistRefs.folderRef("gd", "Films/Bond 007", null).encode())!!
        assertEquals(RclonePlaylistRef.Folder("gd", "Films/Bond 007", null), RclonePlaylistRefs.parse(ordered))

        val shuffled = RcloneItemRef.parse(RclonePlaylistRefs.folderRef("gd", "Films", -42L).encode())!!
        assertEquals(RclonePlaylistRef.Folder("gd", "Films", -42L), RclonePlaylistRefs.parse(shuffled))

        assertNull(RclonePlaylistRefs.parse(RcloneItemRef("gd", "Films/a.mkv")))
        assertNull(RclonePlaylistRefs.parse(RcloneItemRef("gd", "~folder/x/Films")))
        assertTrue(RclonePlaylistRefs.isPlaylist(series))
    }

    private val files = listOf("F/10 c.mkv", "F/2 b.mkv", "F/1 a.mkv", "F/Sub/3 d.mkv").map { hit(it) }

    @Test
    fun aFolderPlaysInFileManagerOrderNumberedFromOne() {
        val entries = RclonePlaylists.folderEntries(files, null)
        assertEquals(listOf("F/1 a.mkv", "F/2 b.mkv", "F/10 c.mkv", "F/Sub/3 d.mkv"), entries.map { it.hit.path })
        assertEquals(listOf(1, 2, 3, 4), entries.map { it.episode })
        assertTrue(entries.all { it.season == 1 })
    }

    @Test
    fun aShuffleIsReproducibleForItsSeedAndKeepsEveryFile() {
        val a = RclonePlaylists.folderEntries(files, 7L)
        val b = RclonePlaylists.folderEntries(files, 7L)
        assertEquals(a.map { it.hit.path }, b.map { it.hit.path })
        assertEquals(files.map { it.path }.toSet(), a.map { it.hit.path }.toSet())
        assertEquals(listOf(1, 2, 3, 4), a.map { it.episode })
        val orders = (1L..20L).map { seed -> RclonePlaylists.folderEntries(files, seed).map { it.hit.path } }.toSet()
        assertNotEquals(1, orders.size)
    }

    @Test
    fun entriesAreFoundAndStepped() {
        val entries = RclonePlaylists.folderEntries(files, null)
        assertEquals("F/2 b.mkv", RclonePlaylists.entryFor(entries, 1, 2)!!.hit.path)
        assertEquals("F/10 c.mkv", RclonePlaylists.next(entries, 1, 2)!!.hit.path)
        assertNull(RclonePlaylists.next(entries, 1, 4))
        assertNull(RclonePlaylists.entryFor(entries, 2, 1))
    }

    @Test
    fun seriesEntriesFollowSeasonAndEpisode() {
        val hits = listOf(
            hit("T/Dark.S02E01.mkv"), hit("T/Dark.S01E02.mkv"), hit("T/Dark.S01E01.mkv"), hit("T/Dark Extras.mkv"),
        )
        val entries = RclonePlaylists.seriesEntries("dark", hits)
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), entries.map { it.season to it.episode })
        assertEquals(emptyList(), RclonePlaylists.seriesEntries("dark", listOf(hit("T/Dark Extras.mkv"))))
    }

    @Test
    fun collectWalksSubFoldersWithinItsBounds() = runTest {
        val tree = mapOf(
            "F" to IndexChildren(listOf("Sub", "Deep"), listOf(hit("F/a.mkv"))),
            "F/Sub" to IndexChildren(emptyList(), listOf(hit("F/Sub/b.mkv"), hit("F/Sub/c.mkv"))),
            "F/Deep" to IndexChildren(listOf("Deeper"), emptyList()),
            "F/Deep/Deeper" to IndexChildren(emptyList(), listOf(hit("F/Deep/Deeper/d.mkv"))),
        )
        val all = RclonePlaylists.collect("F", 100) { tree[it] ?: IndexChildren(emptyList(), emptyList()) }
        assertEquals(setOf("F/a.mkv", "F/Sub/b.mkv", "F/Sub/c.mkv", "F/Deep/Deeper/d.mkv"), all.map { it.path }.toSet())
        val capped = RclonePlaylists.collect("F", 2) { tree[it] ?: IndexChildren(emptyList(), emptyList()) }
        assertEquals(2, capped.size)
    }
}

class RcloneFolderPagerTest {
    @Test
    fun aHugeFolderIsReadPageByPageFoldersFirstThenVideos() = runTest {
        val allFolders = (1..5).map { "d$it" }
        val allVideos = (1..450).map { hit("Big/v" + it.toString().padStart(4, '0') + ".mkv") }
        val folderCalls = ArrayList<Pair<Int, Int>>()
        val videoCalls = ArrayList<Pair<Int, Int>>()
        val pager = FolderPager(
            pageSize = 200,
            folders = { offset, limit -> folderCalls += offset to limit; allFolders.drop(offset).take(limit) },
            videos = { offset, limit -> videoCalls += offset to limit; allVideos.drop(offset).take(limit) },
        )
        val first = pager.next()
        assertEquals(allFolders, first.folders)
        assertTrue(first.videos.isEmpty())
        assertFalse(pager.done)
        val seen = ArrayList<String>()
        var pages = 0
        while (!pager.done) {
            seen += pager.next().videos.map { it.path }
            pages++
        }
        assertEquals(allVideos.map { it.path }, seen)
        assertEquals(3, pages)
        // Never more than one page was asked for at a time, so memory stays one page wide.
        assertTrue((folderCalls + videoCalls).all { it.second == 200 })
        assertEquals(listOf(0, 200, 400), videoCalls.map { it.first })
    }

    @Test
    fun anEmptyFolderIsDoneAtOnce() = runTest {
        val pager = FolderPager(10, { _, _ -> emptyList() }, { _, _ -> emptyList() })
        val page = pager.next()
        assertTrue(page.folders.isEmpty() && page.videos.isEmpty())
        assertTrue(pager.done)
    }

    @Test
    fun aFullLastPageIsFollowedByOneEmptyReadThatEndsIt() = runTest {
        val rows = (1..4).map { hit("F/v$it.mkv") }
        val pager = FolderPager(2, { _, _ -> emptyList() }, { o, l -> rows.drop(o).take(l) })
        assertEquals(2, pager.next().videos.size)
        assertEquals(2, pager.next().videos.size)
        assertFalse(pager.done)
        assertTrue(pager.next().videos.isEmpty())
        assertTrue(pager.done)
    }
}

class RcloneEpisodeOpenTest {
    private val none = RcloneBrowseState()

    @Test
    fun anSxxEyyFileOpensAsAnEpisodeOfItsSeries() {
        val preview = hit("TV/Dark/Dark.S02E03.1080p.mkv").toMetaPreview(none)
        assertEquals("series", preview.type)
        val ref = RclonePlaylistRefs.parse(RcloneItemRef.parse(preview.id)!!) as RclonePlaylistRef.Series
        assertEquals("dark", ref.key)
        assertEquals(2 to 3, ref.focus)
        assertEquals("Dark", preview.name)
    }

    @Test
    fun aSeasonLessEpisodeOpensOnSeasonOne() {
        val preview = hit("A/Show - 04 [1080p].mkv").toMetaPreview(none)
        val ref = RclonePlaylistRefs.parse(RcloneItemRef.parse(preview.id)!!)!!
        assertEquals(1 to 4, ref.focus)
    }

    @Test
    fun aFilmOpensAsAMovie() {
        val preview = hit("Films/Heat.1995.1080p.mkv").toMetaPreview(none)
        assertEquals("movie", preview.type)
        assertEquals(RcloneItemRef("gd", "Films/Heat.1995.1080p.mkv").encode(), preview.id)
    }

    @Test
    fun aFileUnderASeriesHintOpensAsAnEpisodeOfItsFolder() {
        val prefs = RcloneBrowseState().withHint("gd", "Shows/Dark", FolderHint.Series)
        val preview = hit("Shows/Dark/Season 2/05 Alone.mkv").toMetaPreview(prefs)
        assertEquals("series", preview.type)
        val ref = RclonePlaylistRefs.parse(RcloneItemRef.parse(preview.id)!!) as RclonePlaylistRef.Folder
        assertEquals("Shows/Dark", ref.folder)
        assertTrue(ref.hinted)
        assertEquals(2 to 5, ref.focus)
    }

    @Test
    fun aMoviesHintKeepsAnEpisodeNamedFileAsAFilm() {
        val prefs = RcloneBrowseState().withHint("gd", "Films", FolderHint.Movies)
        assertEquals("movie", hit("Films/Doc.S01E02.mkv").toMetaPreview(prefs).type)
    }

    @Test
    fun focusSurvivesTheIdAndPicksTheDefaultEpisode() {
        val ref = RclonePlaylistRefs.seriesRef("gd", "dark", 2 to 1)
        val back = RcloneItemRef.parse(ref.encode())!!
        assertEquals(RclonePlaylistRef.Series("gd", "dark", 2 to 1), RclonePlaylistRefs.parse(back))
        val entries = RclonePlaylists.seriesEntries("dark", listOf(hit("T/Dark.S01E01.mkv"), hit("T/Dark.S02E01.mkv")))
        val meta = RclonePlaylist.meta(back, ResolvedPlaylist("Dark", null, entries))
        assertEquals("${back.encode()}:2:1", meta.defaultVideoId)
        val noFocus = RclonePlaylist.meta(RclonePlaylistRefs.seriesRef("gd", "dark"), ResolvedPlaylist("Dark", null, entries))
        assertEquals("${RclonePlaylistRefs.seriesRef("gd", "dark").encode()}:1:1", noFocus.defaultVideoId)
        val hinted = RclonePlaylistRefs.folderRef("gd", "Shows/Dark", null, hinted = true, focus = 1 to 2)
        assertEquals(
            RclonePlaylistRef.Folder("gd", "Shows/Dark", null, hinted = true, focus = 1 to 2),
            RclonePlaylistRefs.parse(RcloneItemRef.parse(hinted.encode())!!),
        )
    }
}

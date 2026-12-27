package com.nuvio.app.features.rclone

import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibraryWatchedFilter
import com.nuvio.app.features.library.buildCloudProjection
import com.nuvio.app.features.library.buildCloudSections
import com.nuvio.app.features.library.cloudCardLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private fun hit(path: String) = RcloneLiveLogic.hitFor("Nuvio", path, 1000L)

private val none = RcloneBrowseState()

private val courseFolders = listOf("127--29-Mar", "126--29-Mar-Github-Roadmap", "122--15-Mar-Terraform-Workshop")

class RcloneDiscoverGridTest {
    @Test
    fun theLineUnderAPosterIsTheYearElseTheVideoCountAndNeverUnknown() {
        assertEquals("2021", cloudCardLine("2021", null, "1 video"))
        assertEquals("2019 · 24 episodes", cloudCardLine("2019", "24 episodes", null))
        assertEquals("24 episodes", cloudCardLine(null, "24 episodes", null))
        assertEquals("3 videos", cloudCardLine(null, null, "3 videos"))
        assertEquals("3 videos", cloudCardLine("  ", null, "3 videos"))
        assertEquals("", cloudCardLine(null, null, null))
    }

    @Test
    fun theCourseFolderNamesAreNotTitlesAndAreNotSearched() {
        for (name in courseFolders) {
            assertFalse(RcloneLookupNames.isTitleName(name), name)
            assertTrue(RcloneLookupNames.isWeak(name), name)
            assertTrue(RcloneLookupNames.isDatedOrNumbered(name), name)
        }
        assertFalse(RcloneLookupNames.isTitleName("2024-03-15"))
        assertFalse(RcloneLookupNames.isTitleName("127"))
    }

    @Test
    fun realTitlesStillGetALookup() {
        for (name in listOf("Dune (2021)", "Dune.2021.1080p", "12 Angry Men", "2001 A Space Odyssey", "Blade Runner 2049", "S.W.A.T.", "Heat", "Mar Adentro")) {
            assertTrue(RcloneLookupNames.isTitleName(name), name)
            assertFalse(RcloneLookupNames.isDatedOrNumbered(name), name)
        }
    }

    @Test
    fun aPlainFileInADatedFolderIsNotWorthASearchButATaggedOneIs() {
        fun worthy(path: String): Boolean {
            val parsed = RcloneNameParser.parse(RclonePaths.name(path))
            return RcloneArt.isLookupWorthy(path, parsed, RcloneLookupNames.query(path, parsed))
        }
        assertFalse(worthy("127--29-Mar/Recording 1.mp4"))
        assertFalse(worthy("126--29-Mar-Github-Roadmap/Github Roadmap.mp4"))
        assertTrue(worthy("127--29-Mar/Some Film 2019 1080p.mkv"))
        assertTrue(worthy("Movies/Inception.mkv"))
        assertTrue(worthy("Inception.mkv"))
    }

    @Test
    fun theOpenFolderBecomesFolderCardsThenVideoAndArchiveCards() {
        val view = CloudFolderView(
            folders = courseFolders,
            videos = listOf(hit("Course/Dune (2021).mkv"), hit("Course/notes.zip"), hit("Course/Show.S01E01.mkv")),
        )
        val resolved = RcloneCloudLibrary.cardForFile(hit("Course/Show.S01E01.mkv"))
        val built = DiscoverGridCards.build("Nuvio", "Course", view, emptyMap())
        assertEquals(6, built.cards.size)
        assertEquals(List(3) { CloudCardKind.Folder } + CloudCardKind.Movie + CloudCardKind.Movie + CloudCardKind.Series, built.cards.map { it.kind })
        assertTrue(built.cards.take(3).all { RcloneCloudIds.isFolderId(it.id) })
        assertEquals("Course/127--29-Mar", built.cards[0].path)
        assertEquals(3, built.files.size)
        assertEquals(resolved.id, built.cards[5].id)
        assertEquals(CloudSelect.folderKey("Nuvio", "Course/127--29-Mar"), built.selectKey(built.cards[0]))
        assertEquals(CloudSelect.fileKey(hit("Course/Dune (2021).mkv")), built.selectKey(built.cards[3]))
    }

    @Test
    fun aResolvedSeriesFolderReplacesItsPlainFolderCard() {
        val series = RcloneCloudLibrary.build(
            listOf(hit("Course/Show/Season 1/Show.S01E01.mkv"), hit("Course/Show/Season 1/Show.S01E02.mkv")),
            emptyList(), listOf("Nuvio"), none,
        ).single()
        val view = CloudFolderView(listOf("Show"), emptyList())
        val built = DiscoverGridCards.build("Nuvio", "Course", view, mapOf(CloudCards.key("Nuvio", "Course/Show") to series))
        assertEquals(CloudCardKind.Series, built.cards.single().kind)
    }

    @Test
    fun aWalkedFolderKnowsHowManyVideosItHolds() = runTest {
        val tree = mapOf(
            "127--29-Mar" to IndexChildren(emptyList(), listOf(hit("127--29-Mar/Recording 1.mp4"), hit("127--29-Mar/Recording 2.mp4"))),
        )
        val card = RcloneCloudLibrary.cardForFolder("Nuvio", "127--29-Mar", { tree[it] ?: IndexChildren(emptyList(), emptyList()) }, none)
        assertEquals(CloudCardKind.Folder, card.kind)
        assertEquals(2, card.videos)
        assertEquals(1, RcloneCloudLibrary.cardForFile(hit("127--29-Mar/Recording 1.mp4")).videos)
        assertEquals(0, CloudCards.plainFolder("Nuvio", "127--29-Mar").videos)
    }

    private fun cardCount(state: RcloneDiscoverState, runs: Map<String, IndexRunState> = emptyMap()): Pair<CloudGridView?, Int> {
        val view = cloudGridView(state, cloudTitlesMode(state, runs))
        val cards = cloudGridCards(state, view).cards
        val projection = buildCloudProjection(
            sections = buildCloudSections(cards) { null },
            selectedType = null,
            sortOption = LibrarySortOption.DEFAULT,
            selectedGenre = null,
            selectedYear = null,
            watchedFilter = LibraryWatchedFilter.ALL,
            isWatched = { false },
        )
        assertEquals(cards.size, projection.entries.size, "every card reaches the grid")
        return view to cards.size
    }

    @Test
    fun theRootWithOneActiveRemoteDrawsExactlyOneCard() {
        // The 4.2.0 report: header "Cloud", "1 folder", nothing drawn. The list of remotes is the grid too: one card per remote.
        val root = RcloneDiscoverState(activeRemotes = listOf("Nuvio"), view = CloudFolderView(listOf("Nuvio"), emptyList()))
        assertNull(RcloneDiscover.resolve(root.scope, root.path))
        assertEquals(CloudGridView.Root to 1, cardCount(root))
        val card = cloudGridCards(root, CloudGridView.Root).cards.single()
        assertEquals(CloudCardKind.Folder, card.kind)
        assertEquals("Nuvio", card.title)
        assertEquals("Nuvio", card.remote)
        assertEquals(CloudGridView.Folder to 1, cardCount(root.copy(scope = "Nuvio", path = "", view = CloudFolderView(listOf("Course"), emptyList()))))
    }

    @Test
    fun everyViewIsCardsOnlyAndNoRemoteMeansNoGrid() {
        assertNull(cloudGridView(RcloneDiscoverState(), false))
        val hits = listOf(hit("Course/Dune (2021).mkv"), hit("Course/Show.S01E01.mkv"), hit("Course/Show.S01E02.mkv"))
        val folder = RcloneDiscoverState(
            activeRemotes = listOf("Nuvio"), path = "Nuvio/Course",
            view = CloudFolderView(courseFolders, hits.take(2)),
        )
        assertEquals(CloudGridView.Folder to 5, cardCount(folder))
        val titles = folder.copy(titlesMode = true, titles = RcloneTitles.group(hits))
        assertEquals(CloudGridView.Titles to 2, cardCount(titles, mapOf("Nuvio" to IndexRunState.Idle)))
        // No index, no Titles view: the folder cards stay.
        assertEquals(CloudGridView.Folder, cardCount(titles).first)
        val searchCards = RcloneCloudLibrary.build(hits, emptyList(), listOf("Nuvio"), none)
        val search = folder.copy(query = "dune", searchCards = searchCards)
        assertEquals(CloudGridView.Search to searchCards.size, cardCount(search))
        assertTrue(searchCards.size >= 2)
    }
}

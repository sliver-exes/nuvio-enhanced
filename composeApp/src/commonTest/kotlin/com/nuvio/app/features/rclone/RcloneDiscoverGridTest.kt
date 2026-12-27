package com.nuvio.app.features.rclone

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
    fun theOpenFolderBecomesFolderCardsThenVideoCardsWithoutArchives() {
        val view = CloudFolderView(
            folders = courseFolders,
            videos = listOf(hit("Course/Dune (2021).mkv"), hit("Course/notes.zip"), hit("Course/Show.S01E01.mkv")),
        )
        val resolved = RcloneCloudLibrary.cardForFile(hit("Course/Show.S01E01.mkv"))
        val built = DiscoverGridCards.build("Nuvio", "Course", view, emptyMap())
        assertEquals(5, built.cards.size)
        assertEquals(List(3) { CloudCardKind.Folder } + CloudCardKind.Movie + CloudCardKind.Series, built.cards.map { it.kind })
        assertTrue(built.cards.take(3).all { RcloneCloudIds.isFolderId(it.id) })
        assertEquals("Course/127--29-Mar", built.cards[0].path)
        assertEquals(2, built.files.size)
        assertEquals(resolved.id, built.cards[4].id)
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

    @Test
    fun theListOfRemotesIsNeverThePosterGridSoOneActiveRemoteStillDrawsARow() {
        // The 4.2.0 report: header "Cloud", "1 folder", nothing drawn. The remote list (path "", scope all) is a CloudFolderView of
        // remote names, and the grid layout used to draw empty boxes for it (RcloneDiscoverUi, the old `here == null` Box).
        val root = RcloneDiscoverState(activeRemotes = listOf("Nuvio"), view = CloudFolderView(listOf("Nuvio"), emptyList()))
        assertTrue(root.prefs.gridView)
        assertNull(RcloneDiscover.resolve(root.scope, root.path))
        assertFalse(cloudGridActive(root))
        val inside = root.copy(path = "Nuvio")
        assertTrue(cloudGridActive(inside))
        assertTrue(cloudGridActive(root.copy(scope = "Nuvio", path = "")))
        assertFalse(cloudGridActive(inside.copy(prefs = inside.prefs.copy(gridView = false))))
        assertFalse(cloudGridActive(inside.copy(query = "dune")))
        assertFalse(cloudGridActive(inside.copy(titlesMode = true)))
    }
}

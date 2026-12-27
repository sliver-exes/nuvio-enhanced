package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun browserHit(path: String, remote: String = "gd"): IndexHit {
    val name = RclonePaths.name(path)
    val parsed = RcloneNameParser.parse(name)
    return IndexHit(
        remote = remote,
        path = path,
        name = name,
        size = 1_000L,
        title = parsed.title,
        year = parsed.year,
        season = parsed.season,
        episode = parsed.episode,
        badges = "",
    )
}

private fun movieCard(path: String, remote: String = "gd"): CloudCard =
    CloudCard(
        id = RcloneItemRef(remote, path).encode(),
        kind = CloudCardKind.Movie,
        remote = remote,
        path = path,
        title = RclonePaths.name(path),
        year = null,
    )

class CloudSelectionTest {
    private val here = "gd" to "Shows"
    private val view = CloudFolderView(
        folders = listOf("Heat Wave", "Other"),
        videos = listOf(browserHit("Shows/a.mkv"), browserHit("Shows/b.mkv"), browserHit("Shows/pack.zip")),
    )

    @Test
    fun toggleAddsThenRemoves() {
        val key = CloudSelect.fileKey(view.videos[0])
        val on = CloudSelect.toggle(emptySet(), key)
        assertEquals(setOf(key), on)
        assertEquals(emptySet(), CloudSelect.toggle(on, key))
    }

    @Test
    fun keysSeparateFilesFoldersAndRemotes() {
        assertEquals("v:gd:Shows/a.mkv", CloudSelect.fileKey(view.videos[0]))
        assertEquals("d:gd:Shows/Heat Wave", CloudSelect.folderKey("gd", "Shows/Heat Wave"))
        assertFalse(CloudSelect.fileKey(browserHit("x.mkv", "gd")) == CloudSelect.fileKey(browserHit("x.mkv", "od")))
    }

    @Test
    fun selectAllTakesFoldersAndVideosButNoArchives() {
        val all = CloudSelect.all(here, view)
        assertEquals(
            setOf("d:gd:Shows/Heat Wave", "d:gd:Shows/Other", "v:gd:Shows/a.mkv", "v:gd:Shows/b.mkv"),
            all,
        )
    }

    @Test
    fun nothingIsSelectableAboveTheRemotes() {
        assertEquals(emptySet(), CloudSelect.all(null, CloudFolderView(listOf("gd", "od"), emptyList())))
    }

    @Test
    fun theTickedFilesAreOnlyTheTickedOnes() {
        val state = RcloneDiscoverState(
            scope = "gd",
            path = "Shows",
            view = view,
            selection = setOf("v:gd:Shows/b.mkv", "d:gd:Shows/Other"),
        )
        assertTrue(state.selecting)
        assertEquals(listOf("Shows/b.mkv"), CloudSelect.files(state).map { it.path })
    }

    @Test
    fun noSelectionIsNotSelectionMode() {
        assertFalse(RcloneDiscoverState().selecting)
    }
}

class CloudBackOrderTest {
    @Test
    fun selectionGoesFirstThenFoldersUpThenExit() {
        var selection = setOf("v:gd:A/B/x.mkv")
        var path = "A/B"
        val steps = ArrayList<CloudBackStep>()
        while (true) {
            val next = CloudBack.next(selection, path)
            steps += next.step
            if (next.step == CloudBackStep.Exit) break
            selection = next.selection
            path = next.path
        }
        assertEquals(listOf(CloudBackStep.ClearSelection, CloudBackStep.FolderUp, CloudBackStep.FolderUp, CloudBackStep.Exit), steps)
        assertEquals("", path)
        assertEquals(emptySet(), selection)
    }

    @Test
    fun selectionAtTheRootIsClearedBeforeExit() {
        assertEquals(CloudBackStep.ClearSelection, CloudBack.next(setOf("k"), "").step)
        assertEquals(CloudBackStep.Exit, CloudBack.next(emptySet(), "").step)
    }

    @Test
    fun aMergedLoneChildGoesUpTwoLevels() {
        val next = CloudBack.next(emptySet(), "A/B/B", setOf("A/B/B"))
        assertEquals(CloudBackStep.FolderUp, next.step)
        assertEquals("A", next.path)
    }

    @Test
    fun theHeaderButtonShowsExactlyWhenBackHasSomethingToDo() {
        assertFalse(RcloneDiscoverState().canGoBack)
        assertTrue(RcloneDiscoverState(path = "A").canGoBack)
        assertTrue(RcloneDiscoverState(selection = setOf("k")).canGoBack)
    }
}

class CloudScopedSearchTest {
    private val cards = listOf(
        movieCard("Movies/Heat (1995).mkv"),
        movieCard("Shows/Heat Wave/S01E01.mkv"),
        movieCard("Shows/Other/Heat.S01E01.mkv"),
        movieCard("Shows2/Heat.mkv"),
        movieCard("Shows/Heat Wave/S01E02.mkv", remote = "od"),
    )

    @Test
    fun theScopeIsTheOpenFolderOfItsRemote() {
        assertEquals(CloudSearchScope("gd", "Shows/Heat Wave"), CloudSearchScoping.of("gd", "Shows/Heat Wave"))
        assertEquals(CloudSearchScope("gd", "Shows"), CloudSearchScoping.of(null, "gd/Shows"))
        assertEquals(CloudSearchScope("gd", ""), CloudSearchScoping.of(null, "gd"))
    }

    @Test
    fun theRemoteListSearchesEveryRemote() {
        assertEquals(CloudSearchScope(null, ""), CloudSearchScoping.of(null, ""))
    }

    @Test
    fun onlyFilesUnderTheOpenFolderAreKept() {
        val heatWave = CloudSearchScoping.keepUnder(cards, CloudSearchScope("gd", "Shows/Heat Wave"))
        assertEquals(listOf("Shows/Heat Wave/S01E01.mkv"), heatWave.map { it.path })
        val shows = CloudSearchScoping.keepUnder(cards, CloudSearchScope("gd", "Shows"))
        assertEquals(listOf("Shows/Heat Wave/S01E01.mkv", "Shows/Other/Heat.S01E01.mkv"), shows.map { it.path })
    }

    @Test
    fun aSiblingFolderWithTheSamePrefixIsNotInside() {
        assertFalse(CloudSearchScoping.under("Shows2/Heat.mkv", "Shows"))
        assertTrue(CloudSearchScoping.under("Shows/Heat.mkv", "Shows"))
        assertTrue(CloudSearchScoping.under("Shows", "Shows"))
    }

    @Test
    fun theRootKeepsEveryFileOfItsRemote() {
        assertEquals(4, CloudSearchScoping.keepUnder(cards, CloudSearchScope("gd", "")).size)
        assertEquals(5, CloudSearchScoping.keepUnder(cards, CloudSearchScope(null, "")).size)
    }

    @Test
    fun aFolderResultOpensUnderItsRemoteWhenTheScopeIsEveryRemote() {
        assertEquals("gd/Shows/Other", CloudSearchScoping.discoverPath(null, "gd", "Shows/Other"))
        assertEquals("Shows/Other", CloudSearchScoping.discoverPath("gd", "gd", "Shows/Other"))
    }

    @Test
    fun theSearchNeedsTwoLetters() {
        assertFalse(RcloneCloudSearch.isRunnable("h"))
        assertTrue(RcloneCloudSearch.isRunnable("he"))
    }
}

package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalPlaybackTest {
    private fun item(
        id: String,
        videoId: String,
        parent: String = "tt1",
        season: Int? = null,
        episode: Int? = null,
        status: DownloadStatus = DownloadStatus.Completed,
    ) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = parent, parentMetaType = "movie",
        videoId = videoId, title = "T", streamTitle = "S", providerName = "P", sourceUrl = "https://cdn/v.mkv",
        seasonNumber = season, episodeNumber = episode, fileName = "$id.mkv", status = status,
        localFileUri = "content://tree/$id", createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    private val playableWhenCompleted: (DownloadItem) -> DownloadItem? =
        { if (it.status == DownloadStatus.Completed) it else null }

    @Test
    fun localSourcesAreFileAndContentOnly() {
        assertTrue(isLocalPlaybackSource("content://com.android.externalstorage.documents/tree/x/document/y"))
        assertTrue(isLocalPlaybackSource("file:///data/user/0/app/files/downloads/a.mkv"))
        assertTrue(isLocalPlaybackSource("  CONTENT://media/1 "))
        assertFalse(isLocalPlaybackSource("https://cdn.example/a.mkv"))
        assertFalse(isLocalPlaybackSource("http://127.0.0.1:8080/growing"))
        assertFalse(isLocalPlaybackSource(null))
    }

    @Test
    fun movieSelectsItsCompletedDownload() {
        val items = listOf(item("a", "tt1"), item("b", "tt2", parent = "tt2"))
        assertEquals("a", selectPlayableDownload(items, "tt1", null, null, "tt1", playableWhenCompleted)?.id)
        assertEquals("b", selectPlayableDownload(items, "tt2", null, null, null, playableWhenCompleted)?.id)
    }

    @Test
    fun unfinishedDownloadIsNeverSelected() {
        val items = listOf(item("a", "tt1", status = DownloadStatus.Downloading))
        assertNull(selectPlayableDownload(items, "tt1", null, null, "tt1", playableWhenCompleted))
    }

    @Test
    fun anItemWhoseFileIsGoneFallsThroughToTheNextOfTheSlot() {
        val items = listOf(item("gone", "tt1"), item("here", "tt1"))
        val fileExists: (DownloadItem) -> DownloadItem? = { if (it.id == "here") it else null }
        assertEquals("here", selectPlayableDownload(items, "tt1", null, null, "tt1", fileExists)?.id)
    }

    @Test
    fun finishedCopyWinsOverAnUnfinishedOneOfTheSameTitle() {
        val items = listOf(
            item("running", "tt1", status = DownloadStatus.Downloading),
            item("done", "tt1"),
        )
        assertEquals("done", selectPlayableDownload(items, "tt1", null, null, "tt1", playableWhenCompleted)?.id)
    }

    @Test
    fun episodeMatchesByVideoIdThenBySeasonAndEpisode() {
        val items = listOf(
            item("e1", "tt1:1:1", parent = "tt1", season = 1, episode = 1),
            item("e2", "tt1:1:2", parent = "tt1", season = 1, episode = 2),
        )
        assertEquals("e2", selectPlayableDownload(items, "tt1", 1, 2, "tt1:1:2", playableWhenCompleted)?.id)
        // A different video id for the same slot (another addon's id) still finds the file.
        assertEquals("e1", selectPlayableDownload(items, "tt1", 1, 1, "kitsu:9:1", playableWhenCompleted)?.id)
        assertNull(selectPlayableDownload(items, "tt1", 1, 3, "tt1:1:3", playableWhenCompleted))
    }

    @Test
    fun movieLookupDoesNotPickAnEpisode() {
        val items = listOf(item("e1", "tt1:1:1", parent = "tt1", season = 1, episode = 1))
        assertNull(selectPlayableDownload(items, "tt1", null, null, null, playableWhenCompleted))
    }

    @Test
    fun resolveCanSubstituteTheReplacedEntry() {
        val old = item("old", "tt1")
        val redo = item("redo", "tt1", status = DownloadStatus.Downloading).copy(replaces = old)
        val resolve: (DownloadItem) -> DownloadItem? = {
            if (it.status == DownloadStatus.Completed) it else it.replaces?.takeIf { r -> r.status == DownloadStatus.Completed }
        }
        assertEquals("old", selectPlayableDownload(listOf(redo), "tt1", null, null, "tt1", resolve)?.id)
    }
}

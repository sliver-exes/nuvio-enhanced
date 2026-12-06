package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadShareTest {
    private fun item(
        id: String,
        parent: String = id,
        season: Int? = null,
        episode: Int? = null,
        status: DownloadStatus = DownloadStatus.Completed,
        uri: String? = "file:///d/$id.mkv",
    ) = DownloadItem(
        id = id, contentType = if (season != null) "series" else "movie", parentMetaId = parent,
        parentMetaType = if (season != null) "series" else "movie", videoId = id, title = "T",
        seasonNumber = season, episodeNumber = episode, streamTitle = "S", providerName = "P",
        sourceUrl = "https://cdn.example/$id", localFileUri = uri, fileName = "$id.mkv", status = status,
        createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    private val items = listOf(
        item("m1"),
        item("e1", parent = "tt9", season = 1, episode = 1),
        item("e2", parent = "tt9", season = 1, episode = 2, status = DownloadStatus.Downloading),
        item("e3", parent = "tt9", season = 2, episode = 1),
        item("m2", status = DownloadStatus.Failed),
        item("m3", uri = null),
    )

    @Test
    fun showKeyExpandsToItsEpisodes() {
        val ids = selectedDownloadItemIds(items, setOf(showKey("tt9"), "m1"), inShowPage = false)
        assertEquals(listOf("m1", "e1", "e2", "e3"), ids)
    }

    @Test
    fun showPageKeepsEpisodeIds() {
        assertEquals(listOf("e3", "e1"), selectedDownloadItemIds(items, linkedSetOf("e3", "e1"), inShowPage = true))
    }

    @Test
    fun onlyCompletedFilesAreShared() {
        val all = items.map { it.id }
        assertEquals(
            listOf("file:///d/m1.mkv", "file:///d/e1.mkv", "file:///d/e3.mkv"),
            shareableFileUris(items, all) { it.localFileUri },
        )
    }

    @Test
    fun nothingShareableGivesEmptyList() {
        assertEquals(emptyList(), shareableFileUris(items, listOf("e2", "m2", "m3")) { it.localFileUri })
    }
}

package com.nuvio.app.features.library

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals

/** Hotfix 4.5.1 (edge sweep, downloads): the Downloaded grid keeps its order while downloads report progress. */
class LibraryDownloadedOrder451Test {
    private fun record(id: String, created: Long, updated: Long) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = "browser:$id", parentMetaType = "movie", videoId = "browser:$id",
        title = id, streamTitle = "$id.mkv", providerName = "Browser", sourceUrl = "https://e.com/$id",
        fileName = "$id.mkv", localFileUri = null, status = DownloadStatus.Downloading,
        createdAtEpochMs = created, updatedAtEpochMs = updated,
    )

    private fun order(items: List<DownloadItem>) =
        buildDownloadedSections(emptyList(), emptyList(), items) { null }.flatMap { it.items }.map { it.id }

    @Test
    fun aProgressTickDoesNotReorderCards() {
        val before = order(listOf(record("a", created = 100, updated = 100), record("b", created = 200, updated = 200)))
        val after = order(listOf(record("a", created = 100, updated = 900), record("b", created = 200, updated = 300)))
        assertEquals(before, after)
    }
}

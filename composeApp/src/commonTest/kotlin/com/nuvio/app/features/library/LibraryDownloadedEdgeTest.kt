package com.nuvio.app.features.library

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Hotfix 4.5.1 edge sweep: which download a browser card in Library > Downloaded opens. */
class LibraryDownloadedEdgeTest {
    private fun record(id: String, metaId: String, status: DownloadStatus, updated: Long = 0L) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = metaId, parentMetaType = "movie", videoId = metaId,
        title = "File", streamTitle = "File.mkv", providerName = "Browser",
        sourceUrl = "https://e.com/$id", fileName = "$id.mkv", localFileUri = null, status = status,
        createdAtEpochMs = 0L, updatedAtEpochMs = updated,
    )

    @Test
    fun aFinishedFileWinsOverAnyOtherRecordOfTheCard() {
        val items = listOf(
            record("a", "browser:x", DownloadStatus.Failed, updated = 9),
            record("b", "browser:x", DownloadStatus.Completed, updated = 1),
        )
        assertEquals("b", browserDownloadFor(items, "browser:x")?.id)
    }

    @Test
    fun aRunningOrFailedCardStillOpensItsOwnRecord() {
        val items = listOf(
            record("a", "browser:x", DownloadStatus.Downloading),
            record("b", "browser:y", DownloadStatus.Failed),
        )
        assertEquals("a", browserDownloadFor(items, "browser:x")?.id)
        assertEquals("b", browserDownloadFor(items, "browser:y")?.id)
        assertNull(browserDownloadFor(items, "browser:none"))
    }
}

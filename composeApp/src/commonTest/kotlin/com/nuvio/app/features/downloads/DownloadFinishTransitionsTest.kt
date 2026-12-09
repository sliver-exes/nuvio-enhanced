package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadFinishTransitionsTest {
    private fun item(id: String, status: DownloadStatus) = DownloadItem(
        id = id,
        contentType = "movie",
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = "Title $id",
        streamTitle = "",
        providerName = "",
        sourceUrl = "https://example.com/$id.mp4",
        fileName = "$id.mp4",
        status = status,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    @Test
    fun downloadingToCompletedIsReported() {
        val events = finishedTransitions(
            mapOf("a" to DownloadStatus.Downloading),
            listOf(item("a", DownloadStatus.Completed)),
        )
        assertEquals(listOf(DownloadFinishKind.Completed), events.map { it.kind })
    }

    @Test
    fun queuedToFailedIsReported() {
        val events = finishedTransitions(
            mapOf("a" to DownloadStatus.Queued),
            listOf(item("a", DownloadStatus.Failed)),
        )
        assertEquals(listOf(DownloadFinishKind.Failed), events.map { it.kind })
    }

    @Test
    fun unchangedAndUnknownItemsAreSilent() {
        val events = finishedTransitions(
            mapOf("a" to DownloadStatus.Completed, "b" to DownloadStatus.Failed),
            listOf(
                item("a", DownloadStatus.Completed),
                item("b", DownloadStatus.Failed),
                item("c", DownloadStatus.Completed),
            ),
        )
        assertTrue(events.isEmpty())
    }

    @Test
    fun pausedAndDownloadingAreNotFinishes() {
        val events = finishedTransitions(
            mapOf("a" to DownloadStatus.Downloading, "b" to DownloadStatus.Queued),
            listOf(item("a", DownloadStatus.Paused), item("b", DownloadStatus.Downloading)),
        )
        assertTrue(events.isEmpty())
    }
}

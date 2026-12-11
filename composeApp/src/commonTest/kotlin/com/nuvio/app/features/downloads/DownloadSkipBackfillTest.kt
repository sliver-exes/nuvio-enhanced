package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadSkipBackfillTest {
    private fun item(
        status: DownloadStatus,
        uri: String? = "file:///a.mp4",
        skip: List<DownloadSkipInterval> = emptyList(),
    ) = DownloadItem(
        id = "a",
        contentType = "series",
        parentMetaId = "tt1",
        parentMetaType = "series",
        videoId = "tt1:1:1",
        title = "T",
        streamTitle = "",
        providerName = "",
        sourceUrl = "https://example.com/a.mp4",
        localFileUri = uri,
        skipIntervals = skip,
        fileName = "a.mp4",
        status = status,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    @Test
    fun finishedDownloadWithoutSegmentsNeedsBackfill() {
        assertTrue(item(DownloadStatus.Completed).needsSkipBackfill)
    }

    @Test
    fun savedSegmentsOrUnfinishedDownloadsDoNot() {
        val saved = listOf(DownloadSkipInterval(0.0, 90.0, "intro", "introdb"))
        assertFalse(item(DownloadStatus.Completed, skip = saved).needsSkipBackfill)
        assertFalse(item(DownloadStatus.Downloading).needsSkipBackfill)
        assertFalse(item(DownloadStatus.Completed, uri = null).needsSkipBackfill)
    }
}

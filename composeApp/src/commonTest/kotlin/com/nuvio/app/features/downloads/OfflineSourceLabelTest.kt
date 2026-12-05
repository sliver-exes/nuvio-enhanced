package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class OfflineSourceLabelTest {
    private fun item(streamTitle: String, providerName: String, episodeTitle: String? = null) = DownloadItem(
        id = "id",
        contentType = "series",
        parentMetaId = "tt1",
        parentMetaType = "series",
        videoId = "tt1:1:2",
        title = "Show",
        seasonNumber = 1.takeIf { episodeTitle != null },
        episodeNumber = 2.takeIf { episodeTitle != null },
        episodeTitle = episodeTitle,
        streamTitle = streamTitle,
        providerName = providerName,
        sourceUrl = "https://example.test/a.mkv",
        fileName = "a.mkv",
        status = DownloadStatus.Completed,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    @Test
    fun savedLabelsAreKept() {
        val saved = item(streamTitle = "1080p WEB", providerName = "Torrentio")
        assertEquals("1080p WEB", saved.offlineStreamTitle())
        assertEquals("Torrentio", saved.offlineProviderName("Downloaded"))
    }

    @Test
    fun blankLabelsFallBackToTheTitleAndDownloadedLabel() {
        val old = item(streamTitle = "", providerName = "", episodeTitle = "Pilot")
        assertEquals("Pilot", old.offlineStreamTitle())
        assertEquals("Downloaded", old.offlineProviderName("Downloaded"))
        assertEquals("Show", item(streamTitle = " ", providerName = "").copy(streamTitle = "").offlineStreamTitle())
    }
}

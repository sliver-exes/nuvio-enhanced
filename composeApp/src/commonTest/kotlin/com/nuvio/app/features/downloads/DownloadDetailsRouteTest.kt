package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.components.listScrollIndexForEpisode
import com.nuvio.app.toDetailRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadDetailsRouteTest {
    private fun item(season: Int?, episode: Int?) = DownloadItem(
        id = "d1",
        contentType = if (season == null) "movie" else "series",
        parentMetaId = "tt1",
        parentMetaType = if (season == null) "movie" else "series",
        videoId = "tt1:$season:$episode",
        title = "Show",
        seasonNumber = season,
        episodeNumber = episode,
        streamTitle = "stream",
        providerName = "provider",
        sourceUrl = "https://example.test/v.mkv",
        fileName = "v.mkv",
        status = DownloadStatus.Downloading,
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    @Test fun `episode download opens details on its season and episode`() {
        val route = item(3, 7).toDetailRoute()
        assertEquals("tt1", route.id)
        assertEquals(3, route.initialSeasonNumber)
        assertEquals(7, route.initialEpisodeNumber)
    }

    @Test fun `movie download carries no episode`() {
        val route = item(null, null).toDetailRoute()
        assertNull(route.initialSeasonNumber)
        assertNull(route.initialEpisodeNumber)
    }

    private fun video(season: Int, episode: Int) = MetaVideo(id = "tt1:$season:$episode", title = "E$episode", season = season, episode = episode)

    @Test fun `list scroll index points at the preferred episode`() {
        val shown = (1..10).map { video(2, it) }
        assertEquals(12, listScrollIndexForEpisode(shown, 2, 2, 5, firstEpisodeIndex = 8))
    }

    @Test fun `list scroll index is null when another season is displayed`() {
        val shown = (1..10).map { video(1, it) }
        assertNull(listScrollIndexForEpisode(shown, 1, 2, 5, firstEpisodeIndex = 8))
        assertNull(listScrollIndexForEpisode(shown, 1, 1, null, firstEpisodeIndex = 8))
    }
}

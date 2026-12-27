package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.buildTrackingMediaReference
import kotlin.test.Test
import kotlin.test.assertEquals

class TraktScrobbleRepositoryTest {
    @Test
    fun episodeMappingInput_preservesAddonCatalogIdentity() {
        val media = buildTrackingMediaReference(
            contentType = "anime",
            parentMetaId = "anime-addon:the-crow-girl",
            videoId = "tt33307200:1:3",
            title = "The Crow Girl",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode 3",
        )

        val input = media.toTraktEpisodeMappingInput()

        assertEquals("anime-addon:the-crow-girl", input?.contentId)
        assertEquals("anime", input?.contentType)
        assertEquals("tt33307200:1:3", input?.videoId)
        assertEquals(1, input?.season)
        assertEquals(3, input?.episode)
    }

    @Test
    fun episodeMappingInput_forCloudFileUsesMatchedImdbNotFileKey() {
        val cloudId = com.nuvio.app.features.rclone.RcloneItemRef("remote", "Show/S01E03.mkv").encode()
        val media = com.nuvio.app.features.tracking.TrackingMediaReference(
            kind = com.nuvio.app.features.tracking.TrackingMediaKind.SHOW,
            ids = com.nuvio.app.features.tracking.TrackingExternalIds(imdb = "tt33307200"),
            episode = com.nuvio.app.features.tracking.TrackingEpisode(season = 1, number = 3),
            catalog = com.nuvio.app.features.tracking.TrackingCatalogReference(contentId = cloudId, contentType = "cloud", videoId = cloudId),
        )

        val input = media.toTraktEpisodeMappingInput()

        assertEquals("tt33307200", input?.contentId)
        assertEquals("series", input?.contentType)
        assertEquals(null, input?.videoId)
    }
}

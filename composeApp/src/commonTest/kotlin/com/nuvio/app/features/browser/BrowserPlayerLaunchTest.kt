package com.nuvio.app.features.browser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Play in the browser hands to the player. */
class BrowserPlayerLaunchTest {
    private val mirror = ProbedMirror(
        url = "https://cdn.example/movie.mkv",
        headers = emptyMap(),
        status = MirrorStatus.File,
        fileName = "Movie.2020.mkv",
        host = "cdn.example",
    )

    @Test
    fun withoutATitlePageTheLaunchKeepsTheFileAndASyntheticId() {
        val launch = playerLaunchFor(mirror, mirror.url, emptyMap(), 1)
        assertEquals("Movie.2020", launch.title)
        assertTrue(launch.parentMetaId.startsWith("browser:"))
        assertNull(launch.poster)
    }

    @Test
    fun fromATitlePageTheLaunchCarriesTheRealTitleAndArtwork() {
        val context = WebTitleContext(
            metaId = "tt123", metaType = "series", title = "Show",
            poster = "p", background = "b", logo = "l", season = 2, episode = 5, episodeThumbnail = "t",
        )
        val launch = playerLaunchFor(mirror, mirror.url, emptyMap(), 1, context)
        assertEquals("Show", launch.title)
        assertEquals("tt123", launch.parentMetaId)
        assertEquals("tt123:2:5", launch.videoId)
        assertEquals("series", launch.parentMetaType)
        assertEquals("p", launch.poster)
        assertEquals("b", launch.background)
        assertEquals("l", launch.logo)
        assertEquals(2, launch.seasonNumber)
        assertEquals(5, launch.episodeNumber)
        assertEquals("Movie.2020.mkv", launch.streamTitle)
        assertEquals("Browser", launch.providerName)
    }
}

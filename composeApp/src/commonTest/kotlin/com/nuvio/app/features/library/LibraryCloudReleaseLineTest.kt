package com.nuvio.app.features.library

import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryCloudReleaseLineTest {
    @Test
    fun aCardWithoutEpisodesKeepsItsReleaseInfo() {
        assertEquals("2019", cloudReleaseLine("2019", hasYear = true, episodes = null))
    }

    @Test
    fun aSeriesAddsItsEpisodeCountAfterTheYear() {
        assertEquals("2019 · 24 episodes", cloudReleaseLine("2019", hasYear = true, episodes = "24 episodes"))
    }

    @Test
    fun withoutAYearTheCountStandsAlone() {
        assertEquals("1 episode", cloudReleaseLine("Unknown", hasYear = false, episodes = "1 episode"))
    }
}

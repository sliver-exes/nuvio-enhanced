package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneFolderFilterTest {
    private fun hit(name: String) = IndexHit("r", "show/$name", name, 1L, null, null, null, null, "")

    @Test
    fun matchingIgnoresCaseAccentsAndPunctuation() {
        assertTrue(RcloneFolderFilter.matches("A.C.O.D. (2013)", "acod"))
        assertTrue(RcloneFolderFilter.matches("Café Society", "CAFE soc"))
        assertTrue(RcloneFolderFilter.matches("The.Show.S01E02.1080p", "show s01e02"))
        assertFalse(RcloneFolderFilter.matches("Alien", "aliens"))
    }

    @Test
    fun anEmptyQueryMatchesEverything() {
        assertTrue(RcloneFolderFilter.matches("anything", ""))
        assertTrue(RcloneFolderFilter.matches("anything", "  "))
    }

    @Test
    fun applyKeepsOrderAndFiltersFoldersAndVideos() {
        val view = CloudFolderView(
            folders = listOf("Season 1", "Season 2", "Extras"),
            videos = listOf(hit("Show S01E01.mkv"), hit("Show S02E01.mkv")),
            hasMore = true,
            liveFrom = "r",
        )
        val out = RcloneFolderFilter.apply(view, "season")
        assertEquals(listOf("Season 1", "Season 2"), out.folders)
        assertTrue(out.videos.isEmpty())
        assertFalse(out.hasMore)
        assertEquals("r", out.liveFrom)
        assertEquals(listOf("Show S02E01.mkv"), RcloneFolderFilter.apply(view, "s02e01").videos.map { it.name })
        assertEquals(4, RcloneFolderFilter.size(view.copyFolders()))
    }

    private fun CloudFolderView.copyFolders() = CloudFolderView(folders, videos.take(1))
}

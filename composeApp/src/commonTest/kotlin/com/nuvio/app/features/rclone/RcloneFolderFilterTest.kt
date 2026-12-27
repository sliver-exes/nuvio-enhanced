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
        assertEquals(3, RcloneFolderFilter.size(view.copyFolders()))
    }

    private fun CloudFolderView.copyFolders() = CloudFolderView(folders, videos.take(1))

    @Test
    fun likeEscapingMakesPercentUnderscoreAndBackslashLiteral() {
        assertEquals("%100\\% a\\_b\\\\c%", RcloneFolderFilter.likePattern("100% a_b\\c"))
        assertEquals("\\%\\_\\\\", RcloneFolderFilter.escapeLike("%_\\"))
        assertEquals("plain", RcloneFolderFilter.escapeLike("plain"))
    }

    @Test
    fun theSqlKeyDropsSeparatorsAndLowerCases() {
        assertEquals("acod2013", RcloneFolderFilter.sqlKey("A.C.O.D. 2013"))
        assertEquals("dontstop", RcloneFolderFilter.sqlKey("Don't-Stop"))
        assertEquals("ab", RcloneFolderFilter.sqlKey("a_b"))
    }

    @Test
    fun sqlMatchesAgreesWithTheSqlExpressionOnNames() {
        assertTrue(RcloneFolderFilter.sqlMatches("The.Big_Show-1080p", RcloneFolderFilter.sqlKey("big show")))
        assertFalse(RcloneFolderFilter.sqlMatches("The.Big.Show", RcloneFolderFilter.sqlKey("bigger")))
        assertTrue(RcloneFolderFilter.sqlMatches("whatever", ""))
    }

    @Test
    fun theSqlNameExpressionStripsEachSeparatorOnce() {
        assertEquals(
            "replace(replace(replace(replace(replace(lower(f.name),'.',''),' ',''),'_',''),'-',''),'''','')",
            RcloneFolderFilter.sqlName("f.name"),
        )
    }
}

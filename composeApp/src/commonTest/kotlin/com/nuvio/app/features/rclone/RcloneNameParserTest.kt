package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RcloneNameParserTest {
    @Test
    fun episodeWithTagsAndGroup() {
        val p = RcloneNameParser.parse("Show.Name.S02E05.2160p.WEB-DL.DDP5.1.Atmos.HDR.HEVC-GROUP.mkv")
        assertEquals("Show Name", p.title)
        assertNull(p.year)
        assertEquals(2, p.season)
        assertEquals(5, p.episode)
        assertEquals(listOf("2160p", "WEB-DL", "HDR", "HEVC", "Atmos", "DDP"), p.badges)
        assertEquals("GROUP", p.group)
    }

    @Test
    fun movieWithYear() {
        val p = RcloneNameParser.parse("The.Matrix.1999.1080p.BluRay.x264-SPARKS.mkv")
        assertEquals("The Matrix", p.title)
        assertEquals(1999, p.year)
        assertNull(p.season)
        assertNull(p.episode)
        assertEquals(listOf("1080p", "BluRay", "H.264"), p.badges)
        assertEquals("SPARKS", p.group)
    }

    @Test
    fun bracketedYearAndHdrFlavours() {
        val p = RcloneNameParser.parse("Spider-Man Far From Home (2019) [2160p] DV HDR10.mkv")
        assertEquals("Spider-Man Far From Home", p.title)
        assertEquals(2019, p.year)
        assertEquals(listOf("2160p", "HDR", "DV"), p.badges)
    }

    @Test
    fun theLastYearBeforeTheTagsIsTheYear() {
        val p = RcloneNameParser.parse("Blade Runner 2049 (2017).mkv")
        assertEquals("Blade Runner 2049", p.title)
        assertEquals(2017, p.year)
        val numeric = RcloneNameParser.parse("1917.2019.1080p.WEB-DL.H.264.mkv")
        assertEquals("1917", numeric.title)
        assertEquals(2019, numeric.year)
        assertEquals(listOf("1080p", "WEB-DL", "H.264"), numeric.badges)
    }

    @Test
    fun animeNameWithLeadingGroupAndBareEpisodeNumber() {
        val p = RcloneNameParser.parse("[SubsPlease] Frieren - 05 (1080p) [ABCD1234].mkv")
        assertEquals("Frieren", p.title)
        assertNull(p.season)
        assertEquals(5, p.episode)
        assertEquals("SubsPlease", p.group)
        assertEquals(listOf("1080p"), p.badges)
    }

    @Test
    fun crossStyleEpisodeNumbers() {
        val p = RcloneNameParser.parse("Friends 3x07 The One.avi")
        assertEquals("Friends", p.title)
        assertEquals(3, p.season)
        assertEquals(7, p.episode)
    }

    @Test
    fun underscoresAreSpaces() {
        val p = RcloneNameParser.parse("Movie_Title_2020_720p_HDTV.ts")
        assertEquals("Movie Title", p.title)
        assertEquals(2020, p.year)
        assertEquals(listOf("720p", "HDTV"), p.badges)
    }

    @Test
    fun aPersonalFileKeepsItsWholeNameAndHasNoBadges() {
        val p = RcloneNameParser.parse("Study Notes Lecture 04.mp4")
        assertEquals("Study Notes Lecture 04", p.title)
        assertNull(p.year)
        assertNull(p.episode)
        assertEquals(emptyList(), p.badges)
        assertNull(p.group)
    }

    @Test
    fun aNameThatStartsWithATagFallsBackToTheWholeName() {
        assertEquals("1080p", RcloneNameParser.parse("1080p.mkv").title)
    }

    @Test
    fun normalizedTitleIsLowercaseLettersAndDigits() {
        assertEquals("spider man far from home", RcloneNameParser.normalizeTitle("Spider-Man: Far From Home"))
        assertEquals("amelie", RcloneNameParser.normalizeTitle("  Amelie!! "))
    }
}

package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneStreamMatcherTest {
    private fun hit(name: String, size: Long = 1_000_000_000L, remote: String = "gd", folder: String = "Media"): IndexHit {
        val parsed = RcloneNameParser.parse(name)
        return IndexHit(
            remote = remote,
            path = "$folder/$name",
            name = name,
            size = size,
            title = parsed.title,
            year = parsed.year,
            season = parsed.season,
            episode = parsed.episode,
            badges = parsed.badges.joinToString(" "),
        )
    }

    private fun movie(title: String, year: Int?, id: String? = null) = RcloneStreamQuery(title, year, null, null, id)

    private fun episode(title: String, season: Int?, episode: Int) = RcloneStreamQuery(title, null, season, episode)

    private fun fits(query: RcloneStreamQuery, name: String) = RcloneStreamMatcher.match(query, hit(name)) != null

    @Test
    fun titleKeysNormaliseCaseAndPunctuation() {
        assertTrue("blade runner 2049" in RcloneStreamMatcher.titleKeys("Blade Runner: 2049"))
        assertTrue("spider man" in RcloneStreamMatcher.titleKeys("Spider-Man"))
        assertTrue(RcloneStreamMatcher.titleKeys("  !!  ").isEmpty())
    }

    @Test
    fun titleKeysCoverLeadingTheAndAmpersand() {
        val keys = RcloneStreamMatcher.titleKeys("The Matrix")
        assertTrue("the matrix" in keys && "matrix" in keys)
        assertTrue("the office" in RcloneStreamMatcher.titleKeys("Office"))
        // "Tom & Jerry" normalises without the ampersand; the file says "and".
        assertTrue("tom jerry" in RcloneStreamMatcher.titleKeys("Tom and Jerry"))
        assertTrue("tom jerry" in RcloneStreamMatcher.titleKeys("Tom & Jerry"))
    }

    @Test
    fun movieMatchesByTitleAndYear() {
        val q = movie("Dune", 2021)
        assertTrue(fits(q, "Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv"))
        assertTrue(fits(q, "dune (2021) 1080p.mkv"))
    }

    @Test
    fun movieYearMayBeOffByOne() {
        val q = movie("Dune", 2021)
        assertTrue(fits(q, "Dune.2020.1080p.BluRay.x264-GRP.mkv"))
        assertTrue(fits(q, "Dune.2022.1080p.BluRay.x264-GRP.mkv"))
    }

    @Test
    fun movieOfAnotherYearIsNotShown() {
        val q = movie("Dune", 2021)
        assertNull(RcloneStreamMatcher.match(q, hit("Dune.1984.1080p.BluRay.x264-GRP.mkv")))
        assertNull(RcloneStreamMatcher.match(q, hit("Dune.2023.1080p.BluRay.x264-GRP.mkv")))
    }

    @Test
    fun movieWithoutAYearInTheFileNameStillMatchesButRanksBelow() {
        val q = movie("Heat", 1995)
        val plain = assertNotNull(RcloneStreamMatcher.match(q, hit("Heat.1080p.mkv")))
        val exact = assertNotNull(RcloneStreamMatcher.match(q, hit("Heat.1995.1080p.mkv")))
        assertTrue(exact.yearScore > plain.yearScore)
    }

    @Test
    fun titleMustBeEqualNotJustContained() {
        val q = movie("Heat", 1995)
        assertNull(RcloneStreamMatcher.match(q, hit("Heat.Wave.1995.1080p.mkv")))
        assertNull(RcloneStreamMatcher.match(q, hit("Body.Heat.1981.1080p.mkv")))
        assertNull(RcloneStreamMatcher.match(movie("Alien", 1979), hit("Aliens.1986.1080p.mkv")))
    }

    @Test
    fun anEpisodeFileIsNotAMovie() {
        assertNull(RcloneStreamMatcher.match(movie("Fargo", 1996), hit("Fargo.S01E01.1080p.mkv")))
    }

    @Test
    fun episodeNeedsSeasonAndEpisode() {
        val q = episode("Breaking Bad", 2, 5)
        assertTrue(fits(q, "Breaking.Bad.S02E05.1080p.BluRay.x264-GRP.mkv"))
        assertTrue(fits(q, "Breaking Bad - 2x05 - Breakage.mkv"))
        assertNull(RcloneStreamMatcher.match(q, hit("Breaking.Bad.S02E06.1080p.mkv")))
        assertNull(RcloneStreamMatcher.match(q, hit("Breaking.Bad.S03E05.1080p.mkv")))
        assertNull(RcloneStreamMatcher.match(q, hit("Better.Call.Saul.S02E05.1080p.mkv")))
    }

    @Test
    fun episodeIgnoresTheShowYear() {
        assertTrue(fits(episode("Doctor Who", 1, 1), "Doctor.Who.2005.S01E01.720p.HDTV.x264-GRP.mkv"))
    }

    @Test
    fun seasonlessAnimeNamesStandForSeasonOne() {
        val name = "[Group] Frieren - 05 [1080p].mkv"
        assertTrue(fits(episode("Frieren", 1, 5), name))
        assertTrue(fits(episode("Frieren", null, 5), name))
        assertNull(RcloneStreamMatcher.match(episode("Frieren", 2, 5), hit(name)))
    }

    @Test
    fun aRequestWithoutASeasonNeverTakesAnotherSeason() {
        assertNull(RcloneStreamMatcher.match(episode("Show", null, 5), hit("Show.S03E05.mkv")))
    }

    @Test
    fun matchedIdIgnoresTheTitleSpelling() {
        val q = RcloneStreamQuery("Amélie", 2001, null, null, "tt0211915")
        val file = hit("Le.Fabuleux.Destin.d.Amelie.Poulain.2001.1080p.mkv")
        assertNull(RcloneStreamMatcher.match(q, file))
        val ranked = RcloneStreamMatcher.rankWithIds(q, byIdCandidates = listOf(file), byTitleCandidates = emptyList())
        assertEquals(listOf(file.path), ranked.map { it.hit.path })
    }

    @Test
    fun matchedIdEpisodeStillChecksSeasonAndEpisode() {
        val q = RcloneStreamQuery("Show", null, 1, 2, "tt1")
        val right = hit("Anything.S01E02.mkv")
        val wrong = hit("Anything.S01E03.mkv")
        val ranked = RcloneStreamMatcher.rankWithIds(q, listOf(right, wrong), emptyList())
        assertEquals(listOf(right.path), ranked.map { it.hit.path })
    }

    @Test
    fun aFileFoundByIdAndByTitleAppearsOnce() {
        val q = RcloneStreamQuery("Dune", 2021, null, null, "tt1160419")
        val file = hit("Dune.2021.1080p.mkv")
        val ranked = RcloneStreamMatcher.rankWithIds(q, listOf(file), listOf(file))
        assertEquals(1, ranked.size)
    }

    @Test
    fun rankPrefersYearThenResolutionThenSize() {
        val q = movie("Dune", 2021)
        val files = listOf(
            hit("Dune.2020.2160p.mkv", size = 50),
            hit("Dune.2021.1080p.mkv", size = 10),
            hit("Dune.2021.2160p.mkv", size = 20),
            hit("Dune.2021.2160p.REMUX.mkv", size = 90, folder = "Remux"),
        )
        val order = RcloneStreamMatcher.rank(q, files).map { it.hit.name }
        assertEquals(
            listOf("Dune.2021.2160p.REMUX.mkv", "Dune.2021.2160p.mkv", "Dune.2021.1080p.mkv", "Dune.2020.2160p.mkv"),
            order,
        )
    }

    @Test
    fun rankIsCapped() {
        val q = movie("Dune", 2021)
        val files = (1..40).map { hit("Dune.2021.1080p.mkv", folder = "f$it") }
        assertEquals(12, RcloneStreamMatcher.rank(q, files).size)
    }

    @Test
    fun labelShowsRemotePathBadgesAndSize() {
        val file = hit("Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv", size = 13_000_000_000L, remote = "gd", folder = "Movies")
        assertEquals("rclone · gd:Movies/Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv · 2160p WEB-DL HDR HEVC · 12.1 GB", RcloneStreamMatcher.label(file))
    }

    @Test
    fun labelLeavesOutWhatIsMissing() {
        val file = IndexHit("gd", "a/b.mkv", "b.mkv", 0, null, null, null, null, "")
        assertEquals("rclone · gd:a/b.mkv", RcloneStreamMatcher.label(file))
    }

    @Test
    fun sizesUseGbAndMb() {
        assertEquals("700 MB", RcloneStreamMatcher.formatSize(700L * 1024 * 1024))
        assertEquals("1.0 GB", RcloneStreamMatcher.formatSize(1024L * 1024 * 1024))
        assertEquals("", RcloneStreamMatcher.formatSize(0))
    }
}

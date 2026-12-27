package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RcloneSeriesDownloadTest {
    private val keys = RcloneStreamMatcher.titleKeys("The Show")

    private fun ep(path: String, season: Int?, episode: Int?, title: String? = "The Show", size: Long = 100, badges: String = "", matchId: String? = null) =
        IndexHit("r", path, path.substringAfterLast('/'), size, title, null, season, episode, badges, matchId)

    private val files = listOf(
        ep("a/S02E01.mkv", 2, 1),
        ep("a/S01E02.mkv", 1, 2),
        ep("a/S01E01.mkv", 1, 1),
        ep("a/S01E10.mkv", 1, 10),
        ep("a/Other S01E01.mkv", 1, 1, title = "Another Show"),
        ep("a/The Show movie.mkv", null, null),
    )

    private fun select(season: Int? = null, blocked: Set<String> = emptySet(), list: List<IndexHit> = files, metaId: String? = null) =
        RcloneSeriesDownloadLogic.select(list, keys, metaId, season, blocked)

    @Test
    fun episodesComeInSeasonThenEpisodeOrderAndOtherShowsAndMoviesAreLeftOut() {
        assertEquals(listOf("a/S01E01.mkv", "a/S01E02.mkv", "a/S01E10.mkv", "a/S02E01.mkv"), select().files.map { it.path })
    }

    @Test
    fun aSeasonRequestKeepsOnlyThatSeason() {
        assertEquals(listOf("a/S02E01.mkv"), select(season = 2).files.map { it.path })
        assertTrue(select(season = 3).files.isEmpty())
    }

    @Test
    fun oneFilePerEpisodeTheBestResolutionThenTheBiggest() {
        val two = listOf(
            ep("x/lo.mkv", 1, 1, badges = "720p", size = 900),
            ep("x/hi.mkv", 1, 1, badges = "1080p", size = 100),
            ep("x/hi-big.mkv", 1, 1, badges = "1080p", size = 500),
        )
        assertEquals(listOf("x/hi-big.mkv"), select(list = two).files.map { it.path })
    }

    @Test
    fun episodesAlreadyDownloadedOrQueuedAreSkipped() {
        val blocked = setOf(RclonePaths.videoId("r", "a/S01E02.mkv"))
        val plan = select(blocked = blocked)
        assertEquals(1, plan.skipped)
        assertEquals(listOf("a/S01E01.mkv", "a/S01E10.mkv", "a/S02E01.mkv"), plan.files.map { it.path })
        assertEquals(300L, plan.totalBytes)
    }

    @Test
    fun aFileMatchedToTheSeriesByIdIsTakenWhateverItsNameSays() {
        val renamed = listOf(ep("m/odd.mkv", 1, 3, title = "Totally Different", matchId = "tt123"))
        assertEquals(1, select(list = renamed, metaId = "tt123").count)
        assertEquals(0, select(list = renamed, metaId = "tt999").count)
    }

    @Test
    fun aSeasonlessEpisodeCountsAsSeasonOne() {
        val plan = select(season = 1, list = listOf(ep("s/E05.mkv", null, 5)))
        assertEquals(1, plan.count)
    }
}

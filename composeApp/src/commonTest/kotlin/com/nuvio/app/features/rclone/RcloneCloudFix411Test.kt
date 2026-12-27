package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class RcloneCloudFix411Test {
    private fun hit(path: String, remote: String = "r") =
        IndexHit(remote, path, path.substringAfterLast('/'), 100L, null, null, null, null, "")

    private fun status(complete: Long, left: Long = 0) = IndexStatus(IndexRunState.Idle, 1, complete, 10, 0, left)

    @Test
    fun collectSaysWhenTheFolderCapCutsTheWalk() = runTest {
        val wide = RclonePlaylists.collectCapped("", 20_000) { folder ->
            if (folder.isEmpty()) IndexChildren((1..450).map { "d$it" }, emptyList()) else IndexChildren(emptyList(), listOf(hit("$folder/a.mkv")))
        }
        assertTrue(wide.truncated)
        assertTrue(wide.hits.size < 450)
        val small = RclonePlaylists.collectCapped("", 20_000) { IndexChildren(emptyList(), listOf(hit("a.mkv"))) }
        assertFalse(small.truncated)
    }

    @Test
    fun folderSourceReadsIndexFirstAndGoesLiveOnlyForUnlistedFolders() = runTest {
        val index = IndexChildren(emptyList(), listOf(hit("A/idx.mkv")))
        val live = IndexChildren(emptyList(), listOf(hit("A/live.mkv")))
        var liveCalls = 0
        val listed = RcloneFolderSource.resolve(true, { liveCalls++; live }, { index })
        assertEquals("A/idx.mkv", listed.videos.single().path)
        assertEquals(0, liveCalls)
        assertEquals("A/live.mkv", RcloneFolderSource.resolve(false, { live }, { index }).videos.single().path)
        // A failed live call falls back to the index.
        assertEquals("A/idx.mkv", RcloneFolderSource.resolve(false, { null }, { index }).videos.single().path)
    }

    @Test
    fun seriesHintedFolderDownloadsAsEpisodes() {
        val raw = hit("Show/Season 2/05 Title.mkv")
        assertEquals("movie", RcloneDownloads.targetFor(raw).contentType)
        val adjusted = RcloneHints.adjustFor(raw, mapOf("Show" to FolderHint.Series))
        val target = RcloneDownloads.targetFor(adjusted)
        assertEquals("series", target.contentType)
        assertEquals(2, target.season)
        assertEquals(5, target.episode)
    }

    @Test
    fun noHintLeavesTheHitAlone() {
        val raw = hit("Show/05 Title.mkv")
        assertEquals("movie", RcloneDownloads.targetFor(RcloneHints.adjustFor(raw, emptyMap())).contentType)
    }

    @Test
    fun seriesPlanIsPartialWhenAnActiveIndexIsIncomplete() {
        assertTrue(RcloneSeriesDownloadLogic.indexIncomplete(emptyMap(), listOf("r")))
        assertTrue(RcloneSeriesDownloadLogic.indexIncomplete(mapOf("r" to status(0)), listOf("r")))
        assertTrue(RcloneSeriesDownloadLogic.indexIncomplete(mapOf("r" to status(5, left = 2)), listOf("r")))
        assertFalse(RcloneSeriesDownloadLogic.indexIncomplete(mapOf("r" to status(5)), listOf("r")))
        val plan = RcloneFolderDownloadLogic.select(listOf(hit("a.mkv")), "", true, emptySet(), partial = true)
        assertTrue(plan.partial)
    }
}

package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.DOWNLOADED_ADDON_ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hotfix 4.5.1 (issue 451 item 28): a direct-link download lists its own source on the streams page. */
class ForkOwnSourceTest {
    private val labels = ForkOwnSource.Labels(downloaded = "Downloaded", directLink = "Direct link", downloading = "Downloading")

    private fun record(
        id: String,
        status: DownloadStatus,
        name: String = "Avengers-Doomsday.2026.4K-2160p.WEBRip.mkv",
        local: String? = null,
        linked: String? = null,
        linkedType: String? = null,
        url: String = "https://cdn.example/$id/file.mkv",
        metaId: String = "browser:$id",
        downloaded: Long = 0L,
        total: Long? = null,
        updated: Long = 0L,
    ) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = metaId, parentMetaType = "movie", videoId = metaId,
        title = name.substringBeforeLast('.'), streamTitle = name, providerName = "Browser", sourceUrl = url,
        sourceHeaders = mapOf("Referer" to "https://cdn.example/"), fileName = "$id.mkv", localFileUri = local, status = status,
        downloadedBytes = downloaded, totalBytes = total, linkedMetaId = linked, linkedMetaType = linkedType, linkedTitle = linked?.let { "Real Title" },
        createdAtEpochMs = 0L, updatedAtEpochMs = updated,
    )

    private fun rows(items: List<DownloadItem>, id: String = "browser:a", season: Int? = null, episode: Int? = null, local: Boolean = true, running: Boolean = true) =
        ForkOwnSource.streams(items, id, id, season, episode, "movie", labels, localUriOf = { if (local) "file:///dl/${it.id}.mkv" else null }, canPlayRunning = { running })

    @Test
    fun aCompletedDownloadListsItsFileAndItsLink() {
        val out = rows(listOf(record("a", DownloadStatus.Completed, local = "file:///dl/a.mkv")))
        assertEquals(listOf("file:///dl/a.mkv", "https://cdn.example/a/file.mkv"), out.map { it.url })
        assertTrue(out.all { it.addonId == DOWNLOADED_ADDON_ID }, "the existing Downloaded look")
        assertEquals("https://cdn.example/", out.last().behaviorHints.proxyHeaders?.request?.get("Referer"))
    }

    @Test
    fun aRunningDownloadListsTheGrowingFileAndItsLink() {
        val out = rows(listOf(record("a", DownloadStatus.Downloading, downloaded = 420, total = 1000)))
        assertEquals(ForkOwnSource.RUNNING_PREFIX + "a", out.first().url)
        assertEquals("Downloading 42%", out.first().description)
        assertEquals("a", ForkOwnSource.runningRecordId(out.first()))
        assertNull(ForkOwnSource.runningRecordId(out.last()), "the link plays as a link")
        assertEquals(2, out.size)
    }

    @Test
    fun aQueuedOrUnplayableDownloadStillListsItsLink() {
        assertEquals(listOf("https://cdn.example/a/file.mkv"), rows(listOf(record("a", DownloadStatus.Queued))).map { it.url })
        assertEquals(1, rows(listOf(record("a", DownloadStatus.Downloading)), running = false).size)
        assertEquals(1, rows(listOf(record("a", DownloadStatus.Completed, local = "x")), local = false).size, "file gone: only the link")
    }

    @Test
    fun aDeletedDownloadListsNothing() {
        assertTrue(rows(emptyList()).isEmpty())
        assertTrue(rows(listOf(record("b", DownloadStatus.Completed))).isEmpty(), "another download's rows are not this page's")
    }

    @Test
    fun aMatchedDownloadListsOnTheRealTitleToo() {
        val item = record("a", DownloadStatus.Completed, local = "file:///dl/a.mkv", linked = "tt1234567", linkedType = "movie")
        assertEquals(2, rows(listOf(item), id = "tt1234567").size)
        assertTrue(rows(listOf(item), id = "tt7654321").isEmpty())
        assertFalse(ForkOwnSource.belongs(record("x", DownloadStatus.Completed, metaId = "tt1234567"), "tt1234567", "tt1234567", null, null), "only direct-link records")
    }

    @Test
    fun aMatchedSeriesListsOnItsEpisodeOnly() {
        val item = record("a", DownloadStatus.Completed, name = "Show.Name.S02E05.1080p.WEB.x264.mkv", local = "file:///dl/a.mkv", linked = "tt1", linkedType = "series")
        assertEquals(2, rows(listOf(item), id = "tt1", season = 2, episode = 5).size)
        assertTrue(rows(listOf(item), id = "tt1", season = 2, episode = 6).isEmpty())
        assertTrue(rows(listOf(item), id = "tt1").isEmpty())
    }

    @Test
    fun detailsOpensTheRealTitleWhenMatchedAndTheFilePageWhenNot() {
        val matched = ForkOwnSource.target(record("a", DownloadStatus.Completed, linked = "tt1234567", linkedType = "movie"))
        assertEquals(listOf("movie", "tt1234567", "tt1234567", "Real Title"), listOf(matched.type, matched.metaId, matched.videoId, matched.title))
        val episode = ForkOwnSource.target(record("b", DownloadStatus.Completed, name = "Show.Name.S02E05.1080p.mkv", linked = "tt1", linkedType = "series"))
        assertEquals("tt1:2:5", episode.videoId)
        assertEquals(2 to 5, episode.season to episode.episode)
        val plain = ForkOwnSource.target(record("c", DownloadStatus.Completed))
        assertEquals("browser:c", plain.metaId)
        assertEquals("browser:c", plain.videoId)
        val seriesWithoutEpisode = ForkOwnSource.target(record("d", DownloadStatus.Completed, linked = "tt1", linkedType = "series"))
        assertEquals("browser:d", seriesWithoutEpisode.metaId, "no episode in the name: the file page")
    }
}

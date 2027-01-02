package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartialPlaybackTest {
    private val mb = 1024L * 1024L

    @AfterTest
    fun reset() {
        StreamingPriority.onPlaybackStopped()
    }

    private fun item(
        status: DownloadStatus = DownloadStatus.Downloading,
        downloaded: Long = 100 * mb,
        total: Long? = 1000 * mb,
        url: String = "https://cdn.example/video.mkv",
        torrent: DownloadTorrentSource? = null,
    ) = DownloadItem(
        id = "d1", contentType = "movie", parentMetaId = "tt1", parentMetaType = "movie",
        videoId = "tt1", title = "T", streamTitle = "S", providerName = "P", sourceUrl = url,
        torrent = torrent, sourceHeaders = mapOf("Cookie" to "a=b"), fileName = "t.mkv", status = status,
        downloadedBytes = downloaded, totalBytes = total, createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    @Test
    fun needsFivePercentAndTwentyMegabytes() {
        assertFalse(PartialPlayback.isPlayable(49 * mb, 1000 * mb))
        assertTrue(PartialPlayback.isPlayable(50 * mb, 1000 * mb))
        // 5% of a 200 MB file is only 10 MB: the 20 MB floor decides.
        assertFalse(PartialPlayback.isPlayable(19 * mb, 200 * mb))
        assertTrue(PartialPlayback.isPlayable(20 * mb, 200 * mb))
        // A big file passes the floor long before 5%.
        assertFalse(PartialPlayback.isPlayable(20 * mb, 10_000 * mb))
    }

    @Test
    fun unknownTotalNeverPlays() {
        assertFalse(PartialPlayback.isPlayable(500 * mb, null))
        assertFalse(PartialPlayback.isPlayable(500 * mb, 0L))
    }

    private fun part(safe: Long, size: Long = 300 * mb) =
        PartialFileLocation("/d/t.mkv.part", "/d/t.mkv", "file:/d/t.mkv", size, { safe })

    @Test
    fun playIsOfferedOnlyForASafeLocalPrefix() {
        val running = item(downloaded = 300 * mb)
        assertTrue(running.canPlayPartially({ false }) { part(safe = 60 * mb) })
        // Holes: 300 MB written but only 10 MB contiguous, so the threshold is not met.
        assertFalse(running.canPlayPartially({ false }) { part(safe = 10 * mb) })
        assertTrue(item(status = DownloadStatus.Paused).canPlayPartially({ false }) { part(safe = 60 * mb) })
    }

    @Test
    fun noLocalPartMeansNoPlayNeverTheSourceUrl() {
        assertFalse(item(url = "torrent://abc", torrent = DownloadTorrentSource(infoHash = "abc")).canPlayPartially({ false }) { null })
        assertTrue(item().canPlayPartially({ false }) { null }, "a link plays from its source (fork:hotfix451)")
        assertFalse(item(downloaded = 10 * mb).canPlayPartially({ false }) { part(safe = 60 * mb) })
        assertFalse(item(total = null).canPlayPartially({ false }) { part(safe = 60 * mb) })
    }

    @Test
    fun onlyRunningOrPausedItemsPlay() {
        assertFalse(item(status = DownloadStatus.Queued).canPlayPartially({ false }) { part(safe = 60 * mb) })
        assertFalse(item(status = DownloadStatus.Failed).canPlayPartially({ false }) { part(safe = 60 * mb) })
        assertFalse(item(status = DownloadStatus.Completed).canPlayPartially({ false }) { part(safe = 60 * mb) })
    }

    @Test
    fun torrentPlaysFromItsPartOnly() {
        val torrent = DownloadTorrentSource(infoHash = "abc")
        val running = item(url = "torrent://abc", torrent = torrent)
        assertTrue(running.canPlayPartially({ false }) { part(safe = 60 * mb) })
        assertFalse(running.canPlayPartially({ false }) { null })
        assertFalse(item(url = "torrent://abc", torrent = torrent, status = DownloadStatus.Failed).canPlayPartially({ false }) { part(safe = 60 * mb) })
    }
}

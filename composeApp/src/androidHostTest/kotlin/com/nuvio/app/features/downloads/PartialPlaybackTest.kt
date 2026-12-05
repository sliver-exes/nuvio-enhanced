package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartialPlaybackTest {
    private val mb = 1024L * 1024L

    @AfterTest
    fun reset() {
        LiveDownloadSources.remove("d1")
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

    @Test
    fun directDownloadPlaysItsSourceWithHeaders() {
        val source = item().partialPlaySource()
        assertEquals("https://cdn.example/video.mkv", source?.url)
        assertEquals(mapOf("Cookie" to "a=b"), source?.headers)
        assertTrue(item(status = DownloadStatus.Paused).canPlayPartially())
        assertFalse(item(status = DownloadStatus.Queued).canPlayPartially())
        assertFalse(item(status = DownloadStatus.Failed).canPlayPartially())
        assertFalse(item(status = DownloadStatus.Completed).canPlayPartially())
        assertFalse(item(downloaded = 10 * mb).canPlayPartially())
    }

    @Test
    fun torrentPlaysOnlyWhileItsStreamIsLive() {
        val torrent = DownloadTorrentSource(infoHash = "abc")
        val running = item(url = "torrent://abc", torrent = torrent)
        assertNull(running.partialPlaySource())
        LiveDownloadSources.put("d1", "http://127.0.0.1:9000/s/1")
        assertEquals("http://127.0.0.1:9000/s/1", running.partialPlaySource()?.url)
        assertTrue(running.canPlayPartially())
        LiveDownloadSources.remove("d1")
        assertFalse(running.canPlayPartially())
    }

    @Test
    fun watchedDownloadIsNeverThrottled() {
        StreamingPriority.onPlayback(isLoading = true, positionMs = 0L, bufferedPositionMs = 0L)
        assertTrue(StreamingPriority.shouldThrottle("d1"))
        StreamingPriority.watch("d1")
        assertFalse(StreamingPriority.shouldThrottle("d1"))
        assertTrue(StreamingPriority.shouldThrottle("other"))
        StreamingPriority.onPlaybackStopped()
        assertFalse(StreamingPriority.shouldThrottle("other"))
    }
}

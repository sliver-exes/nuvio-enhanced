package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalPartialPlaybackTest {
    private val mb = 1024L * 1024L

    @AfterTest
    fun reset() = GrowingLocalFiles.remove("file:/d/t.mkv")

    private fun item(
        status: DownloadStatus = DownloadStatus.Downloading,
        downloaded: Long = 100 * mb,
        total: Long? = 1000 * mb,
        torrent: DownloadTorrentSource? = null,
    ) = DownloadItem(
        id = "d1", contentType = "movie", parentMetaId = "tt1", parentMetaType = "movie",
        videoId = "tt1", title = "T", streamTitle = "S", providerName = "P",
        sourceUrl = "https://cdn.example/video.mkv", torrent = torrent,
        sourceHeaders = mapOf("Cookie" to "a=b"), fileName = "t.mkv", status = status,
        downloadedBytes = downloaded, totalBytes = total, createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    private fun part(size: Long = 100 * mb) = PartialFileLocation("/d/t.mkv.part", "/d/t.mkv", "file:/d/t.mkv", size)

    @Test
    fun playableLocalPartPlaysTheLocalFileUnderItsFinalName() {
        val source = assertNotNull(item().localPartialSource(part()))
        assertEquals("file:/d/t.mkv", source.url)
        assertTrue(source.headers.isEmpty())
        val growing = assertNotNull(source.growing)
        assertEquals("/d/t.mkv.part", growing.partPath)
        assertEquals(1000 * mb, growing.totalBytes)
    }

    @Test
    fun noPartFileKeepsTheSourceUrl() {
        assertNull(item().localPartialSource(null))
        assertEquals("https://cdn.example/video.mkv", item().partialPlaySource()?.url)
    }

    @Test
    fun torrentAndFinishedItemsNeverUseTheLocalFile() {
        assertNull(item(torrent = DownloadTorrentSource(infoHash = "h")).localPartialSource(part()))
        assertNull(item(status = DownloadStatus.Completed).localPartialSource(part()))
        assertNull(item(status = DownloadStatus.Failed).localPartialSource(part()))
    }

    @Test
    fun aPartShorterThanReportedOrTooSmallIsNotPlayed() {
        assertNull(item().localPartialSource(part(size = 50 * mb)))
        assertNull(item(downloaded = 10 * mb).localPartialSource(part(size = 10 * mb)))
        assertNull(item(total = null).localPartialSource(part()))
    }

    @Test
    fun pausedItemPlaysItsPrefix() {
        assertNotNull(item(status = DownloadStatus.Paused).localPartialSource(part()))
    }

    @Test
    fun mpvFollowsOnlyAStillExistingPart() {
        val source = assertNotNull(item().localPartialSource(part()))
        GrowingLocalFiles.put(source.url, assertNotNull(source.growing))
        assertEquals("appending:///d/t.mkv.part", GrowingLocalFiles.mpvAppendingSource(source.url) { true })
        // After the rename the .part is gone and mpv opens the finished file.
        assertNull(GrowingLocalFiles.mpvAppendingSource(source.url) { false })
        assertNull(GrowingLocalFiles.mpvAppendingSource("https://x/y.mkv") { true })
        assertFalse(GrowingLocalFiles.forUrl("file:/other") != null)
    }
}

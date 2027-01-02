package com.nuvio.app.features.downloads

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private fun part(size: Long = 100 * mb, safe: Long = size) =
        PartialFileLocation("/d/t.mkv.part", "/d/t.mkv", "file:/d/t.mkv", size, { safe })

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
    fun noPartFileMeansNothingToPlayForATorrentAndTheSourceForALink() {
        val torrent = DownloadTorrentSource(infoHash = "h")
        assertNull(item(torrent = torrent).localPartialSource(null))
        assertEquals(false, item(torrent = torrent).canPlayPartially({ false }) { null })
        // fork:hotfix451: a link plays from its source when nothing is on disk yet
        val source = assertNotNull(item().localPartialSource(null))
        assertNotNull(source.growing?.openRemote)
        assertEquals(0L, assertNotNull(source.growing).safeBytes())
        assertEquals(true, item().canPlayPartially({ false }) { null })
    }

    @Test
    fun everyActiveLinkPlaysFromTheSource() {
        listOf(DownloadStatus.Queued, DownloadStatus.Paused, DownloadStatus.Downloading).forEach { status ->
            val source = assertNotNull(item(status = status, downloaded = 10 * mb).localPartialSource(part(size = 10 * mb).copy(remoteFill = true)), "$status")
            assertEquals("d1", source.growing?.downloadId)
        }
        assertNull(item(status = DownloadStatus.Failed, downloaded = 0L).localPartialSource(part(size = 0).copy(remoteFill = true)), "failed with no data")
        assertNotNull(item(status = DownloadStatus.Failed, downloaded = 10 * mb).localPartialSource(part(size = 10 * mb).copy(remoteFill = true)))
        assertNull(item(status = DownloadStatus.Completed).localPartialSource(part().copy(remoteFill = true)))
        assertNull(item(total = null).localPartialSource(part().copy(remoteFill = true)), "no size, no loopback Content-Length")
    }

    @Test
    fun torrentPlaysItsPartButFinishedItemsDoNot() {
        assertNotNull(item(torrent = DownloadTorrentSource(infoHash = "h")).localPartialSource(part()))
        assertNull(item(status = DownloadStatus.Completed).localPartialSource(part()))
        assertNull(item(status = DownloadStatus.Failed).localPartialSource(part()))
    }

    @Test
    fun aPartShorterThanReportedOrTooSmallIsNotPlayed() {
        assertNull(item(downloaded = 10 * mb).localPartialSource(part(size = 10 * mb)))
        assertNull(item(total = null).localPartialSource(part()))
    }

    @Test
    fun onlyTheSafePrefixCountsNotTheFileLength() {
        // Segments leave holes: 300 MB written in place, but only 10 MB contiguous.
        assertNull(item(downloaded = 300 * mb).localPartialSource(part(size = 300 * mb, safe = 10 * mb)))
        val source = assertNotNull(item(downloaded = 300 * mb).localPartialSource(part(size = 300 * mb, safe = 60 * mb)))
        assertEquals(60 * mb, assertNotNull(source.growing).safeBytes())
    }

    @Test
    fun pausedItemPlaysItsPrefix() {
        assertNotNull(item(status = DownloadStatus.Paused).localPartialSource(part()))
    }

    @Test
    fun backgroundSessionDownloadIsOfferedOnItsReportedBytesWithoutAPart() {
        // No .part yet, bytes held by the platform's background session.
        assertEquals(true, item().canPlayPartially({ true }) { null })
        // fork:follow452: a link plays at any progress (from its source); only a non-link keeps the 5% rule
        assertEquals(true, item(downloaded = 1 * mb).canPlayPartially({ true }) { null })
        assertEquals(true, item(downloaded = 0L).canPlayPartially({ true }) { null })
        assertEquals(false, item(downloaded = 10 * mb, torrent = DownloadTorrentSource(infoHash = "h")).canPlayPartially({ true }) { null })
        assertEquals(false, item(total = null).canPlayPartially({ true }) { null }, "size unknown: nothing to range over")
        assertEquals(true, item(status = DownloadStatus.Paused).canPlayPartially({ true }) { null }, "paused: from the source")
    }

    @Test
    fun awaitingTransferPlaysTheLocalFileAndWaitsForTheBytes() {
        val empty = part(size = 0, safe = 0)
        assertNull(item().localPartialSource(empty))
        val source = assertNotNull(item().localPartialSource(empty, awaitingTransfer = true))
        assertEquals("file:/d/t.mkv", source.url)
        assertEquals(0L, assertNotNull(source.growing).safeBytes())
        assertNull(item(downloaded = 10 * mb).localPartialSource(empty, awaitingTransfer = true))
    }

    @Test
    fun fileCheckBucketChangesOnlyEveryFewMegabytes() {
        assertEquals(partialPlayBucket(0L), partialPlayBucket(4 * mb - 1))
        assertEquals(partialPlayBucket(4 * mb) , partialPlayBucket(4 * mb + 1))
        assertEquals(partialPlayBucket(0L) + 1, partialPlayBucket(4 * mb))
    }

    @Test
    fun backgroundSessionLinkStaysInSessionAndPlaysFromSourceAtOnePercent() {
        // fork:follow452: no move to the in-app transfer, so no bytes are dropped; the prefix is read from disk, the rest from the link
        val link = item(downloaded = 10 * mb)
        assertTrue(link.playsFromSourceInBackgroundSession())
        assertTrue(!item(torrent = DownloadTorrentSource(infoHash = "h")).playsFromSourceInBackgroundSession())
        val source = assertNotNull(link.localPartialSource(part(size = 0, safe = 0), isRunning = { false }))
        val growing = assertNotNull(source.growing)
        assertNotNull(growing.openRemote)
        assertEquals(false, growing.isRunning())
        assertEquals(0L, growing.safeBytes())
    }
}

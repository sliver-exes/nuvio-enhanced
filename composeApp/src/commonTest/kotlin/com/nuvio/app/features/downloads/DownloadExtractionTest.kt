package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchiveJobPhase
import com.nuvio.app.features.archive.ArchiveJobState
import com.nuvio.app.features.archive.ExtractProgressThrottle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DownloadExtractionTest {
    private fun item(id: String, status: DownloadStatus = DownloadStatus.Completed) = DownloadItem(
        id = id,
        contentType = "movie",
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = "Title $id",
        streamTitle = "",
        providerName = "",
        sourceUrl = "https://example.com/$id.zip",
        fileName = "$id.zip",
        status = status,
        downloadedBytes = 500L,
        totalBytes = 500L,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    private fun job(id: String, phase: ArchiveJobPhase, done: Long = 0L, total: Long = 0L) =
        ArchiveJobState(downloadId = id, title = "t", phase = phase, bytesDone = done, bytesTotal = total)

    @Test
    fun noJobsReturnsTheSameStateObject() {
        val state = DownloadsUiState(listOf(item("a")))
        assertSame(state, state.withExtraction(emptyMap()))
    }

    @Test
    fun finishedJobsAndOtherItemsChangeNothing() {
        val state = DownloadsUiState(listOf(item("a"), item("b")))
        val jobs = mapOf(
            "a" to job("a", ArchiveJobPhase.Done, 90L, 100L),
            "zzz" to job("zzz", ArchiveJobPhase.Extracting, 1L, 2L),
        )
        assertSame(state, state.withExtraction(jobs))
    }

    @Test
    fun extractingJobShowsAsDownloadingWithUnpackedBytes() {
        val state = DownloadsUiState(listOf(item("a"), item("b")))
        val shown = state.withExtraction(mapOf("a" to job("a", ArchiveJobPhase.Extracting, 250L, 1_000L)))
        val a = shown.items.first { it.id == "a" }
        assertEquals(DownloadStatus.Downloading, a.status)
        assertEquals(250L, a.downloadedBytes)
        assertEquals(1_000L, a.totalBytes)
        assertEquals(0.25f, a.progressFraction)
        assertTrue(a.extracting)
        assertTrue(a.isActive)
        // The other item is the same object, and the stored list is untouched.
        assertSame(state.items[1], shown.items[1])
        assertEquals(DownloadStatus.Completed, state.items[0].status)
    }

    @Test
    fun preparingJobHasUnknownSize() {
        val shown = DownloadsUiState(listOf(item("a"))).withExtraction(mapOf("a" to job("a", ArchiveJobPhase.Preparing)))
        val a = shown.items.single()
        assertTrue(a.extracting)
        assertNull(a.totalBytes)
        assertEquals(0f, a.progressFraction)
    }

    @Test
    fun pausedOrRunningDownloadsAreNeverOverlaid() {
        val state = DownloadsUiState(listOf(item("a", DownloadStatus.Downloading), item("b", DownloadStatus.Paused)))
        val jobs = mapOf(
            "a" to job("a", ArchiveJobPhase.Extracting, 1L, 2L),
            "b" to job("b", ArchiveJobPhase.Extracting, 1L, 2L),
        )
        assertSame(state, state.withExtraction(jobs))
    }

    @Test
    fun extractingFlagIsNeverStored() {
        val payload = DownloadsCodec.encodePayload(listOf(item("a").copy(extracting = true)))
        assertFalse(payload.contains("extracting"))
        assertFalse(DownloadsCodec.decodePayload(payload).items.single().extracting)
    }

    @Test
    fun throttleAllowsOnePostPerInterval() {
        val throttle = ExtractProgressThrottle(1_000L)
        assertTrue(throttle.shouldPost(10_000L))
        assertFalse(throttle.shouldPost(10_001L))
        assertFalse(throttle.shouldPost(10_999L))
        assertTrue(throttle.shouldPost(11_000L))
        assertFalse(throttle.shouldPost(11_500L))
        assertTrue(throttle.shouldPost(12_600L))
    }

    @Test
    fun throttleRecoversWhenTheClockGoesBack() {
        val throttle = ExtractProgressThrottle(1_000L)
        assertTrue(throttle.shouldPost(50_000L))
        assertTrue(throttle.shouldPost(40_000L))
        assertFalse(throttle.shouldPost(40_100L))
    }
}

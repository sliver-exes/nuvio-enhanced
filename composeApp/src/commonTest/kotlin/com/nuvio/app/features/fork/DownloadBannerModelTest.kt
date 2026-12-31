package com.nuvio.app.features.fork

import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DownloadBannerModelTest {
    private var clock = 1_000L
    private val model = DownloadBannerModel(now = { clock })

    private fun item(
        id: String,
        status: DownloadStatus,
        downloaded: Long = 0L,
        total: Long? = null,
        error: String? = null,
    ) = DownloadItem(
        id = id,
        contentType = "movie",
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = "Title $id",
        streamTitle = "",
        providerName = "",
        sourceUrl = "https://example.com/$id.mp4",
        fileName = "$id.mp4",
        status = status,
        downloadedBytes = downloaded,
        totalBytes = total,
        errorMessage = error,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    @Test
    fun aQueuedDownloadShowsOneEntryThatIsStarting() {
        model.started("a", "Alpha")
        val state = assertNotNull(model.state.value)
        assertEquals(listOf("Alpha"), state.entries.map { it.title })
        assertEquals(BannerPhase.Starting, state.entries.single().phase)
        assertEquals(1_000L + 30_000L, state.expiresAtMs)
    }

    @Test
    fun startsCloseTogetherCollapseIntoOneBanner() {
        model.started("a", "A")
        clock += 2_000
        model.started("b", "B")
        clock += 2_000
        model.rejected("C", DownloadEnqueueResult.MissingUrl)
        val state = assertNotNull(model.state.value)
        assertEquals(3, state.entries.size)
        assertEquals(2, state.startedCount())
        assertEquals(BannerCounts(downloading = 2, failed = 1, done = 0), state.counts())
        // The window runs from the latest start.
        assertEquals(clock + 30_000L, state.expiresAtMs)
    }

    @Test
    fun theBannerExpiresAfterThirtySeconds() {
        model.started("a", "A")
        clock += 29_999
        model.tick()
        assertNotNull(model.state.value)
        clock += 1
        model.tick()
        assertNull(model.state.value)
    }

    @Test
    fun aStartAfterExpiryOpensAFreshBanner() {
        model.started("a", "A")
        clock += 31_000
        model.started("b", "B")
        assertEquals(listOf("B"), model.state.value!!.entries.map { it.title })
    }

    @Test
    fun dismissClosesAtOnce() {
        model.started("a", "A")
        model.dismiss()
        assertNull(model.state.value)
    }

    @Test
    fun progressShowsAsAPercentage() {
        model.started("a", "A")
        model.onItems(listOf(item("a", DownloadStatus.Downloading, downloaded = 250, total = 1000)))
        val entry = model.state.value!!.entries.single()
        assertEquals(BannerPhase.Downloading, entry.phase)
        assertEquals(25, entry.percent)
    }

    @Test
    fun aFailureInsideTheWindowUpdatesTheBanner() {
        model.started("a", "A")
        clock += 12_000
        model.onItems(listOf(item("a", DownloadStatus.Failed, error = "HTTP 403")))
        val entry = model.state.value!!.entries.single()
        assertEquals(BannerPhase.Failed, entry.phase)
        assertEquals("HTTP 403", entry.reason)
    }

    @Test
    fun aCompletedDownloadShowsDone() {
        model.started("a", "A")
        model.onItems(listOf(item("a", DownloadStatus.Completed, downloaded = 10, total = 10)))
        assertEquals(BannerPhase.Done, model.state.value!!.entries.single().phase)
    }

    @Test
    fun theCollapsedSummaryCountsEachState() {
        model.started("a", "A")
        model.started("b", "B")
        model.started("c", "C")
        model.onItems(
            listOf(
                item("a", DownloadStatus.Downloading, downloaded = 1, total = 10),
                item("b", DownloadStatus.Failed, error = "boom"),
                item("c", DownloadStatus.Queued),
            ),
        )
        assertEquals(BannerCounts(downloading = 2, failed = 1, done = 0), model.state.value!!.counts())
    }

    @Test
    fun aRemovedDownloadLeavesTheBannerAndAnEmptyOneCloses() {
        model.started("a", "A")
        model.onItems(emptyList())
        assertNull(model.state.value)
    }

    @Test
    fun aRefusedStartIsShownWithItsReason() {
        model.rejected("Link", DownloadEnqueueResult.UnsupportedFormat)
        val entry = model.state.value!!.entries.single()
        assertEquals(BannerPhase.Rejected, entry.phase)
        assertEquals(DownloadEnqueueResult.UnsupportedFormat, entry.rejected)
    }

    @Test
    fun enqueuedHookFindsTheNewDownloadAndReportsRefusals() {
        val old = item("old", DownloadStatus.Downloading)
        val fresh = item("new", DownloadStatus.Queued)
        ForkDownloadBannerHooks.enqueued("New", DownloadEnqueueResult.Queued, setOf("old"), listOf(fresh, old))
        assertEquals("new", ForkDownloadBanner.model.state.value!!.entries.single().downloadId)
        ForkDownloadBanner.model.dismiss()
        ForkDownloadBannerHooks.enqueued("Bad", DownloadEnqueueResult.TorrentsDisabled, setOf("old"), listOf(old))
        assertEquals(BannerPhase.Rejected, ForkDownloadBanner.model.state.value!!.entries.single().phase)
        ForkDownloadBanner.model.dismiss()
    }

    @Test
    fun openDownloadsNavigatesAndClosesTheBanner() {
        var navigated = 0
        model.started("a", "A")
        model.openDownloads { navigated++ }
        assertEquals(1, navigated)
        assertNull(model.state.value)
    }
}

package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadSchedulerTest {
    private fun torrent(id: String, status: DownloadStatus = DownloadStatus.Queued, createdAt: Long = 0) = DownloadItem(
        id = id,
        contentType = "movie",
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = id,
        streamTitle = "stream",
        providerName = "provider",
        sourceUrl = "magnet:?xt=urn:btih:$id",
        torrent = DownloadTorrentSource(infoHash = "0123456789abcdef0123456789abcdef01234567"),
        fileName = "$id.mkv",
        status = status,
        createdAtEpochMs = createdAt,
        updatedAtEpochMs = createdAt,
    )

    private val policy = DownloadQueuePolicy(
        maxDownloads = DownloadQueuePolicy.MAX_ACTIVE_DOWNLOADS,
        maxEpisodesPerShow = 3,
        maxShows = 3,
        isNetworkAllowed = true,
    )

    private fun List<DownloadItem>.ids(statuses: DownloadStatus) = filter { it.status == statuses }.map { it.id }

    @Test fun `the cap is three and the settings cannot raise it`() {
        assertEquals(3, DownloadQueuePolicy.MAX_ACTIVE_DOWNLOADS)
        assertEquals(3, DownloadConcurrencyLimit.TotalDownloads.clamp(5))
        val items = (1..6).map { torrent("t$it", createdAt = it.toLong()) }
        assertEquals(listOf("t1", "t2", "t3"), policy.startable(items).map { it.id })
    }

    @Test fun `running items count against the cap`() {
        val items = listOf(torrent("run", DownloadStatus.Downloading, 0)) + (1..4).map { torrent("t$it", createdAt = it.toLong()) }
        assertEquals(listOf("t1", "t2"), policy.startable(items).map { it.id })
    }

    @Test fun `queue starts in creation order`() {
        val items = listOf(torrent("c", createdAt = 3), torrent("a", createdAt = 1), torrent("b", createdAt = 2))
        assertEquals(listOf("a", "b", "c"), policy.startable(items).map { it.id })
    }

    @Test fun `items without metadata wait and ready ones are promoted past them`() {
        val items = (1..5).map { torrent("t$it", createdAt = it.toLong()) }
        val ready = setOf("t2", "t4", "t5")
        assertEquals(listOf("t2", "t4", "t5"), policy.startable(items) { it.id in ready }.map { it.id })
        // Only the first three ready items start when more are ready than there are slots.
        val allReady = setOf("t2", "t3", "t4", "t5")
        assertEquals(listOf("t2", "t3", "t4"), policy.startable(items) { it.id in allReady }.map { it.id })
    }

    @Test fun `an item whose metadata arrives later takes the next free slot`() {
        var items = (1..4).map { torrent("t$it", createdAt = it.toLong()) }
        val ready = mutableSetOf("t2", "t3", "t4")
        fun advance() {
            val start = policy.startable(items) { it.id in ready }.map { it.id }.toSet()
            items = items.map { if (it.id in start) it.copy(status = DownloadStatus.Downloading) else it }
        }
        advance()
        assertEquals(listOf("t2", "t3", "t4"), items.ids(DownloadStatus.Downloading))
        ready += "t1"
        advance()
        assertEquals(listOf("t1"), items.ids(DownloadStatus.Queued))
        items = items.map { if (it.id == "t3") it.copy(status = DownloadStatus.Completed) else it }
        advance()
        assertEquals(listOf("t1", "t2", "t4"), items.ids(DownloadStatus.Downloading))
    }

    @Test fun `a failed item frees its slot for the next one`() {
        var items = (1..4).map { torrent("t$it", createdAt = it.toLong()) }
        fun advance() {
            val start = policy.startable(items).map { it.id }.toSet()
            items = items.map { if (it.id in start) it.copy(status = DownloadStatus.Downloading) else it }
        }
        advance()
        assertEquals(listOf("t4"), items.ids(DownloadStatus.Queued))
        items = items.map { if (it.id == "t2") it.copy(status = DownloadStatus.Failed) else it }
        advance()
        assertEquals(listOf("t1", "t3", "t4"), items.ids(DownloadStatus.Downloading))
    }

    @Test fun `no network starts nothing`() {
        val offline = policy.copy(isNetworkAllowed = false)
        assertTrue(offline.startable(listOf(torrent("a"))).isEmpty())
    }

    private class Harness(scope: TestScope) {
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val discarded = mutableListOf<String>()
        val failed = mutableMapOf<String, String>()
        var resolved = 0
        var running = 0
        var peak = 0
        val tracker = TorrentMetadataTracker(
            scope = scope,
            resolve = { item ->
                running++
                peak = maxOf(peak, running)
                try {
                    gates.getOrPut(item.id) { CompletableDeferred() }.await()
                } finally {
                    running--
                }
            },
            discard = { discarded += it.id },
            onResolved = { resolved++ },
            onFailed = { item, message -> failed[item.id] = message },
        )
    }

    @Test fun `metadata lookups run four at a time and mark pending until done`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        val items = (1..6).map { torrent("t$it", createdAt = it.toLong()) }
        h.tracker.request(items)
        runCurrent()
        assertEquals(4, h.peak)
        assertEquals(6, h.tracker.pending.value.size)
        assertFalse(h.tracker.isReady(items[0]))
        (1..6).forEach { h.gates.getOrPut("t$it") { CompletableDeferred() }.complete(Unit) }
        advanceUntilIdle()
        assertEquals(6, h.resolved)
        assertTrue(h.tracker.pending.value.isEmpty())
        assertTrue(items.all(h.tracker::isReady))
    }

    @Test fun `a failed lookup reports and is not ready`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        val bad = torrent("bad")
        val tracker = TorrentMetadataTracker(this, { error("no peers") }, {}, {}, { item, m -> h.failed[item.id] = m })
        tracker.request(listOf(bad))
        advanceUntilIdle()
        assertEquals("no peers", h.failed["bad"])
        assertFalse(tracker.isReady(bad))
        assertTrue(tracker.pending.value.isEmpty())
    }

    @Test fun `forgetting a ready item discards it and consuming does not`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        val items = listOf(torrent("a"), torrent("b"))
        h.tracker.request(items)
        items.forEach { h.gates.getOrPut(it.id) { CompletableDeferred() }.complete(Unit) }
        advanceUntilIdle()
        h.tracker.consume("a")
        h.tracker.forget("a")
        h.tracker.forget("b")
        assertEquals(listOf("b"), h.discarded)
        assertFalse(h.tracker.isReady(items[1]))
    }

    @Test fun `forgetting a pending item cancels its lookup`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        val item = torrent("a")
        h.tracker.request(listOf(item))
        runCurrent()
        h.tracker.forget("a")
        advanceUntilIdle()
        assertEquals(0, h.running)
        assertEquals(0, h.resolved)
        assertTrue(h.tracker.pending.value.isEmpty())
    }
}

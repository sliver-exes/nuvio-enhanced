package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadQueuePolicyTest {
    private fun item(
        id: String,
        status: DownloadStatus = DownloadStatus.Queued,
        createdAt: Long = 0,
        show: String? = "show",
        episode: Int? = 1,
    ) = DownloadItem(
        id = id,
        contentType = if (episode == null) "movie" else "series",
        parentMetaId = show.orEmpty(),
        parentMetaType = if (episode == null) "movie" else "series",
        videoId = id,
        title = id,
        seasonNumber = episode?.let { 1 },
        episodeNumber = episode,
        streamTitle = "stream",
        providerName = "provider",
        sourceUrl = "https://example.test/video.mkv",
        fileName = "$id.mkv",
        status = status,
        createdAtEpochMs = createdAt,
        updatedAtEpochMs = createdAt,
    )

    @Test fun `network policy blocks starts`() {
        assertFalse(DownloadQueuePolicy(3, 2, 2, false).canStart("show", emptyList()))
    }

    @Test fun `queued items remain queued while network policy disallows downloads`() {
        val queued = listOf(item("first", createdAt = 1), item("second", createdAt = 2))
        assertEquals(null, DownloadQueuePolicy(3, 2, 2, false).nextToStart(queued))
        assertEquals(2, queued.count { it.status == DownloadStatus.Queued })
    }

    @Test fun `total limit blocks starts`() {
        val running = listOf(item("a", DownloadStatus.Downloading), item("b", DownloadStatus.Downloading, show = "other"))
        assertFalse(DownloadQueuePolicy(2, 3, 3, true).canStart("third", running))
    }

    @Test fun `per show limit blocks starts`() {
        assertFalse(DownloadQueuePolicy(4, 1, 3, true).canStart("show", listOf(item("a", DownloadStatus.Downloading))))
    }

    @Test fun `max shows blocks new show`() {
        assertFalse(DownloadQueuePolicy(4, 2, 1, true).canStart("other", listOf(item("a", DownloadStatus.Downloading))))
    }

    @Test fun `movie with null show key may start`() {
        assertTrue(DownloadQueuePolicy(1, 1, 1, true).canStart(null, emptyList()))
    }

    @Test fun `next queued is oldest eligible and skips blocked item`() {
        val items = listOf(
            item("blocked", createdAt = 1, show = "blocked"),
            item("newer", createdAt = 3, show = "active"),
            item("older", createdAt = 2, show = "active"),
            item("running", DownloadStatus.Downloading, show = "active"),
        )
        val policy = DownloadQueuePolicy(3, 2, 1, true)
        assertEquals("older", policy.nextToStart(items)?.id)
    }

    private fun torrent(id: String, status: DownloadStatus = DownloadStatus.Queued, createdAt: Long = 0, show: String = id) =
        item(id, status, createdAt, show).copy(torrent = DownloadTorrentSource(infoHash = "0123456789abcdef0123456789abcdef01234567"))

    @Test fun `up to three torrents run at once and the fourth waits`() {
        val running = (1..3).map { torrent("running$it", DownloadStatus.Downloading, createdAt = it.toLong()) }
        val items = running + listOf(torrent("fourth", createdAt = 4), item("direct", createdAt = 5, show = "other"))
        assertEquals("direct", DownloadQueuePolicy(9, 9, 9, true).nextToStart(items)?.id)
        val two = running.take(2) + torrent("third", createdAt = 4)
        assertEquals("third", DownloadQueuePolicy(9, 9, 9, true).nextToStart(two)?.id)
    }

    @Test fun `a torrent counts toward the total limit`() {
        val items = listOf(
            torrent("running", DownloadStatus.Downloading, createdAt = 1),
            item("a", DownloadStatus.Downloading, show = "a"),
            item("queued", createdAt = 3, show = "b"),
        )
        assertEquals(null, DownloadQueuePolicy(2, 3, 3, true).nextToStart(items))
    }

    @Test fun `a queued torrent starts next to a direct download`() {
        val items = listOf(item("a", DownloadStatus.Downloading, show = "a"), torrent("next", createdAt = 2))
        assertEquals("next", DownloadQueuePolicy(3, 3, 3, true).nextToStart(items)?.id)
    }

    @Test fun `completing one of three starts the next queued items in order`() {
        val policy = DownloadQueuePolicy(3, 3, 3, true)
        val running = listOf(
            item("e1", DownloadStatus.Downloading, createdAt = 1, episode = 1),
            item("e10", DownloadStatus.Downloading, createdAt = 2, episode = 10),
            item("e11", DownloadStatus.Downloading, createdAt = 3, episode = 11),
        )
        // E13 and E8 were started before and bounced back to Queued with partial progress.
        val queued = listOf(
            item("e13", createdAt = 4, episode = 13).copy(downloadedBytes = 5_000L, totalBytes = 50_000L),
            item("e8", createdAt = 5, episode = 8).copy(downloadedBytes = 6_000L, totalBytes = 50_000L),
        )
        assertEquals(null, policy.nextToStart(running + queued))

        val afterFirst = running.map { if (it.id == "e1") it.copy(status = DownloadStatus.Completed) else it } + queued
        assertEquals(listOf("e13"), policy.startable(afterFirst).map { it.id })

        val afterSecond = afterFirst.map { if (it.id == "e10") it.copy(status = DownloadStatus.Failed) else it }
        assertEquals(listOf("e13", "e8"), policy.startable(afterSecond).map { it.id })

        val afterPause = running.map { if (it.id == "e11") it.copy(status = DownloadStatus.Paused) else it } + queued
        assertEquals(listOf("e13"), policy.startable(afterPause).map { it.id })
    }

    @Test fun `a stalled queue with a free slot is started by the next tick`() {
        val policy = DownloadQueuePolicy(3, 3, 3, true)
        val stalled = listOf(
            item("run", DownloadStatus.Downloading, createdAt = 1, episode = 1),
            item("q1", createdAt = 2, episode = 2),
            item("q2", createdAt = 3, episode = 3),
        )
        assertEquals("startable", policy.skipReason(stalled[1], stalled))
        assertEquals(listOf("q1", "q2"), policy.startable(stalled).map { it.id })
    }

    @Test fun `skip reasons name the limit that holds an item back`() {
        val running = (1..3).map { item("r$it", DownloadStatus.Downloading, createdAt = it.toLong(), episode = it) }
        val queued = item("q", createdAt = 9, episode = 9)
        assertEquals("total limit", DownloadQueuePolicy(3, 3, 3, true).skipReason(queued, running + queued))
        assertEquals("network not allowed", DownloadQueuePolicy(3, 3, 3, false).skipReason(queued, listOf(queued)))
        assertEquals("show limit", DownloadQueuePolicy(3, 1, 3, true).skipReason(queued, listOf(running[0], queued)))
    }

    private fun fetching(item: DownloadItem, prefetching: Boolean = false, resolving: Boolean = false, slot: Boolean = false) =
        isFetchingTorrentMetadata(item, prefetching, resolving) { slot }

    @Test fun `a running torrent still resolving its metadata is fetching, not queued`() {
        val running = torrent("a", DownloadStatus.Downloading)
        assertTrue(fetching(running, resolving = true))
        assertFalse(fetching(running, resolving = false))
    }

    @Test fun `a queued torrent fetches only when it would take a free slot`() {
        val queued = torrent("a")
        assertTrue(fetching(queued, prefetching = true, slot = true))
        assertFalse(fetching(queued, prefetching = true, slot = false))
        assertFalse(fetching(queued, prefetching = false, slot = true))
    }

    @Test fun `direct and finished downloads never show fetching metadata`() {
        assertFalse(fetching(item("d", DownloadStatus.Downloading), prefetching = true, resolving = true, slot = true))
        assertFalse(fetching(torrent("p", DownloadStatus.Paused), prefetching = true, resolving = true, slot = true))
    }

    @Test fun `items behind the torrent limit do not take a free slot`() {
        val running = (1..3).map { torrent("running$it", DownloadStatus.Downloading, createdAt = it.toLong()) }
        val fourth = torrent("fourth", createdAt = 4)
        val policy = DownloadQueuePolicy(9, 9, 9, true)
        assertFalse(policy.takesFreeSlot(fourth, running + fourth))
        assertTrue(policy.takesFreeSlot(fourth, running.take(2) + fourth))
    }
}

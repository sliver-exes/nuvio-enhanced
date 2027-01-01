package com.nuvio.app.fork

import com.nuvio.app.features.downloads.DownloadTorrentStatsStore
import com.nuvio.app.features.p2p.P2P_MAX_TRACKERS
import com.nuvio.app.features.p2p.P2P_PUBLIC_TRACKERS
import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import com.nuvio.app.features.p2p.P2pStreamRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

class ForkTorrentHooksTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"
    private val addon = "udp://addon.example:1337/announce"
    private val passkeyTracker = "https://tracker.private.example/announce?passkey=0123456789abcdef0123456789abcdef"
    private val pathKeyTracker = "https://tracker.private.example/0123456789abcdefABCDEF0123456789/announce"

    private fun request(vararg trackers: String) =
        P2pStreamRequest(infoHash = hash, fileIdx = null, trackers = trackers.toList())

    @Test
    fun publicTorrentGetsAddonTrackersThenTheWholePublicList() {
        val merged = ForkTorrentHooks.magnetTrackers(request(addon))
        assertEquals(addon, merged.first())
        assertTrue(P2P_PUBLIC_TRACKERS.first() in merged)
        assertTrue(ForkTorrentHooks.EXTRA_PUBLIC_TRACKERS.first() in merged)
        assertEquals(merged.size, merged.map { it.lowercase().trimEnd('/') }.toSet().size)
        assertTrue(merged.size <= P2P_MAX_TRACKERS)
    }

    @Test
    fun publicListAloneStaysUnderTheMagnetSizeLimit() {
        val merged = ForkTorrentHooks.magnetTrackers(request())
        assertEquals(P2P_PUBLIC_TRACKERS.size + ForkTorrentHooks.EXTRA_PUBLIC_TRACKERS.size, merged.size)
        assertTrue(merged.joinToString("&tr=").length < 8 * 1024)
    }

    @Test
    fun privateTorrentKeepsOnlyItsOwnPasskeyTrackers() {
        for (tracker in listOf(passkeyTracker, pathKeyTracker)) {
            val req = request(tracker, addon)
            assertTrue(ForkTorrentHooks.isPrivate(req), tracker)
            assertEquals(listOf(tracker, addon), ForkTorrentHooks.magnetTrackers(req))
            assertFalse(ForkTorrentHooks.magnetTrackers(req).any { it in P2P_PUBLIC_TRACKERS })
        }
    }

    @Test
    fun publicTrackersAreNotTakenForPrivateOnes() {
        val all = P2P_PUBLIC_TRACKERS + ForkTorrentHooks.EXTRA_PUBLIC_TRACKERS
        assertTrue(all.none(ForkTorrentHooks::looksLikePrivateAnnounce))
        assertFalse(ForkTorrentHooks.isPrivate(request(addon, "https://tracker.example/announce")))
        assertFalse(ForkTorrentHooks.looksLikePrivateAnnounce("udp://tracker.example:1337/announce?passkey=0123456789abcdef"))
    }

    @Test
    fun privateFlagSwitchesDhtPexLsdPublicTrackersAndCachesOff() {
        val priv = ForkTorrentHooks.discovery(request(passkeyTracker))
        assertFalse(priv.dht)
        assertFalse(priv.pex)
        assertFalse(priv.lsd)
        assertFalse(priv.publicTrackers)
        assertFalse(priv.publicCaches)
        assertFalse(ForkTorrentHooks.allowPublicCaches(request(passkeyTracker)))
        val pub = ForkTorrentHooks.discovery(request(addon))
        assertTrue(pub.dht && pub.pex && pub.lsd && pub.publicTrackers && pub.publicCaches)
    }

    @Test
    fun peersRowIsFedWhileTheTransferRunsAndClearedAfter() = runTest {
        val key = "feed-test"
        var calls = 0
        val sample: suspend () -> P2pDownloadStreamStats? = {
            calls++
            P2pDownloadStreamStats(connectedPeers = calls * 10, connectedSeeds = calls, downloadRateBytesPerSecond = 1000L * calls)
        }
        val done = CompletableDeferred<Unit>()
        val job = launch {
            ForkTorrentHooks.withStatsFeed(key, intervalMs = 1_000L, sample = sample) { done.await() }
        }
        advanceTimeBy(2_500L)
        val mid = DownloadTorrentStatsStore.stats.value[key]
        assertEquals(3, calls)
        assertEquals(P2pDownloadStreamStats(30, 3, 3000L), mid)
        done.complete(Unit)
        job.join()
        assertNull(DownloadTorrentStatsStore.stats.value[key])
    }

    @Test
    fun failingSampleNeverBreaksTheTransfer() = runTest {
        val result = ForkTorrentHooks.withStatsFeed("feed-fail", intervalMs = 1_000L, sample = { error("engine gone") }) {
            delay(2_500L)
            "done"
        }
        assertEquals("done", result)
        assertNull(DownloadTorrentStatsStore.stats.value["feed-fail"])
    }

    @Test
    fun waitingRowShowsWhileQueuedBehindTheSlots() = runTest {
        val key = "queue-test"
        val slots = Semaphore(1)
        val release = CompletableDeferred<Unit>()
        val first = launch { ForkTorrentHooks.withSlot("other", slots) { release.await() } }
        advanceTimeBy(1L)
        val second = launch { ForkTorrentHooks.withSlot(key, slots) { } }
        advanceTimeBy(1L)
        assertTrue(key in DownloadTorrentStatsStore.queued.value)
        release.complete(Unit)
        first.join()
        second.join()
        assertFalse(key in DownloadTorrentStatsStore.queued.value)
    }
}

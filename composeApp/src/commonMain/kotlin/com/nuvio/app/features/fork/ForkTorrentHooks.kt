package com.nuvio.app.fork

import com.nuvio.app.features.downloads.DownloadTorrentStatsStore
import com.nuvio.app.features.p2p.P2P_MAX_TRACKERS
import com.nuvio.app.features.p2p.P2P_PUBLIC_TRACKERS
import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.mergeP2pTrackers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * What the app leaves to the swarm and the public internet for one torrent.
 *
 * DHT, PEX and LSD are switched off per torrent by libtorrent itself once the metadata says
 * `private=1` (torrent.cpp should_announce_dht / lsd_announce, ut_pex.cpp create_ut_pex_plugin,
 * all `priv()` checks), so the engine needs no flag from us. What we control is what we hand it:
 * public trackers and public `.torrent` caches must never see a private torrent's info hash.
 */
internal data class TorrentDiscovery(
    val dht: Boolean,
    val pex: Boolean,
    val lsd: Boolean,
    val publicTrackers: Boolean,
    val publicCaches: Boolean,
)

/**
 * Area O5 torrent hooks: public tracker list, private torrents, and the seeds/peers row of a
 * torrent download. Upstream files call these in one line each, marked `// fork:torrent:*`.
 */
internal object ForkTorrentHooks {
    /**
     * Public trackers on top of the engine's base list. The base list and these are the announce
     * URLs of ngosang/trackerslist (trackers_best.txt, GPL-2.0), a list of network addresses that
     * lists every maintainer of those trackers; credit goes to ngosang and the tracker operators.
     */
    internal val EXTRA_PUBLIC_TRACKERS = listOf(
        "udp://open.tracker.cl:1337/announce",
        "udp://tracker.bittor.pw:1337/announce",
        "udp://tracker.corpscorp.online:80/announce",
        "http://tracker.qu.ax:6969/announce",
        "http://tracker.dler.org:6969/announce",
        "http://tracker.dler.com:6969/announce",
        "http://tracker2.dler.org:80/announce",
        "https://tracker.aburaya.live:443/announce",
        "https://track3r.site:443/announce",
        "https://t1.hloli.org:443/announce",
        "http://tracker.edkj.club:6969/announce",
    )

    private val PASSKEY_QUERY_KEYS = setOf("passkey", "authkey", "torrent_pass", "pid", "secure", "key", "token", "auth")
    private val TOKEN_SEGMENT = Regex("[A-Za-z0-9_-]{16,}")

    /** Whether an announce URL carries a personal key (`?passkey=`, `/<token>/announce`), which only private trackers use. */
    fun looksLikePrivateAnnounce(url: String): Boolean {
        val lower = url.trim().removePrefix("tracker:").trim()
        if (!lower.startsWith("http://", true) && !lower.startsWith("https://", true)) return false
        val afterScheme = lower.substringAfter("://")
        val path = afterScheme.substringAfter('/', "").substringBefore('?')
        val query = afterScheme.substringAfter('?', "")
        if (query.isNotEmpty() && query.split('&').any { pair ->
                pair.substringBefore('=').lowercase() in PASSKEY_QUERY_KEYS && pair.substringAfter('=', "").length >= 8
            }
        ) return true
        val segments = path.split('/').filter { it.isNotEmpty() }
        val announceAt = segments.indexOfLast { it.startsWith("announce", ignoreCase = true) }
        return announceAt > 0 && TOKEN_SEGMENT.matches(segments[announceAt - 1])
    }

    /** True when the addon's own trackers show the torrent is on a private tracker. */
    fun isPrivate(request: P2pStreamRequest): Boolean = request.trackers.any(::looksLikePrivateAnnounce)

    fun discovery(request: P2pStreamRequest): TorrentDiscovery = discovery(isPrivate(request))

    fun discovery(private: Boolean): TorrentDiscovery = TorrentDiscovery(
        dht = !private,
        pex = !private,
        lsd = !private,
        publicTrackers = !private,
        publicCaches = !private,
    )

    /**
     * The trackers for [request]'s magnet. Public torrents: the addon's, then the public list.
     * Private torrents: only what the addon gave (passkey URLs intact), nothing public added.
     */
    fun magnetTrackers(request: P2pStreamRequest): List<String> =
        if (discovery(request).publicTrackers) {
            mergeP2pTrackers(request.trackers, fallback = P2P_PUBLIC_TRACKERS + EXTRA_PUBLIC_TRACKERS, limit = P2P_MAX_TRACKERS)
        } else {
            mergeP2pTrackers(request.trackers, limit = P2P_MAX_TRACKERS)
        }

    /** Public `.torrent` caches are asked for the info hash, so a private torrent never goes to them. */
    fun allowPublicCaches(request: P2pStreamRequest): Boolean = discovery(request).publicCaches

    /**
     * Runs [block] once a transfer slot is free, showing the row as waiting while it queues
     * behind [slots] (the row reads [DownloadTorrentStatsStore.queued]).
     */
    suspend fun <T> withSlot(key: String?, slots: Semaphore, block: suspend () -> T): T {
        if (key != null && slots.availablePermits == 0) DownloadTorrentStatsStore.setQueued(key, true)
        try {
            return slots.withPermit {
                if (key != null) DownloadTorrentStatsStore.setQueued(key, false)
                block()
            }
        } finally {
            if (key != null) DownloadTorrentStatsStore.setQueued(key, false)
        }
    }

    /** Feeds the seeds/peers row of download [key] once a second while [block] runs. */
    suspend fun <T> withStatsFeed(
        key: String?,
        intervalMs: Long = STATS_INTERVAL_MS,
        sample: suspend () -> P2pDownloadStreamStats?,
        block: suspend () -> T,
    ): T {
        if (key == null) return block()
        try {
            return coroutineScope {
                val feeder = launch {
                    while (true) {
                        val stats = try {
                            sample()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (stats != null) DownloadTorrentStatsStore.update(key, stats)
                        delay(intervalMs)
                    }
                }
                try {
                    block()
                } finally {
                    feeder.cancel()
                }
            }
        } finally {
            DownloadTorrentStatsStore.remove(key)
        }
    }

    const val STATS_INTERVAL_MS = 1_000L
}

package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.TorrentDownloadEngine

/**
 * Downloads a torrent's file through a loopback stream of the dedicated download engine, so the
 * regular transfer (progress, pause/resume with Range, notifications, export folder) is reused
 * unchanged. Up to [TorrentDownloadEngine.MAX_PARALLEL] run at once, independent of playback.
 */
internal object AndroidTorrentDownload {
    /** Fetches the torrent's metadata ahead of its turn; the download picks it up when it starts. */
    suspend fun prepare(item: DownloadItem) {
        TorrentDownloadEngine.prepare(item.id, requestFor(item))
    }

    /** Drops metadata fetched by [prepare] for an item that will not start. */
    suspend fun discard(item: DownloadItem) {
        TorrentDownloadEngine.discard(item.id)
    }

    private fun requestFor(item: DownloadItem): P2pStreamRequest {
        val torrent = checkNotNull(item.torrent) { "Not a torrent download" }
        P2pSettingsRepository.ensureLoaded()
        check(P2pSettingsRepository.uiState.value.p2pEnabled) {
            "P2P streaming is turned off in Settings"
        }
        return P2pStreamRequest(
            infoHash = torrent.infoHash,
            fileIdx = torrent.fileIdx,
            filename = torrent.filename,
            trackers = torrent.trackers,
            season = item.seasonNumber,
            episode = item.episodeNumber,
        )
    }

    /**
     * Starts the torrent and runs [transfer] with an item whose source is the engine's local URL.
     * The torrent is dropped afterwards, whether the transfer finished, paused or failed, so it
     * never keeps seeding.
     */
    suspend fun <T> withLocalSource(item: DownloadItem, transfer: suspend (DownloadItem) -> T): T {
        val request = requestFor(item)
        return TorrentDownloadEngine.withStream(request, preparedKey = item.id) { localUrl ->
            LiveDownloadSources.put(item.id, localUrl)
            try {
                transfer(item.copy(sourceUrl = localUrl)).also {
                    // A player reading this stream would fail if it closed now.
                    StreamingPriority.awaitUnwatched(item.id)
                }
            } finally {
                LiveDownloadSources.remove(item.id)
            }
        }
    }
}

package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Downloads a torrent's file through the P2P engine's loopback stream, so the regular transfer
 * (progress, pause/resume with Range, notifications, export folder) is reused unchanged.
 */
internal object AndroidTorrentDownload {
    // The engine serves one stream at a time.
    private val gate = Mutex()

    /**
     * Starts the torrent and runs [transfer] with an item whose source is the engine's local URL.
     * The torrent is shut down afterwards, whether the transfer finished, paused or failed, so it
     * never keeps seeding.
     */
    suspend fun <T> withLocalSource(item: DownloadItem, transfer: suspend (DownloadItem) -> T): T {
        val torrent = checkNotNull(item.torrent) { "Not a torrent download" }
        return gate.withLock {
            P2pSettingsRepository.ensureLoaded()
            check(P2pSettingsRepository.uiState.value.p2pEnabled) {
                "P2P streaming is turned off in Settings"
            }
            // Playback owns the engine; taking it over would cut the video.
            check(P2pStreamingEngine.state.value.isIdle()) {
                "The torrent engine is playing a stream. Resume the download afterwards."
            }
            val localUrl = P2pStreamingEngine.startStream(
                P2pStreamRequest(
                    infoHash = torrent.infoHash,
                    fileIdx = torrent.fileIdx,
                    filename = torrent.filename,
                    trackers = torrent.trackers,
                    season = item.seasonNumber,
                    episode = item.episodeNumber,
                ),
            )
            try {
                transfer(item.copy(sourceUrl = localUrl))
            } finally {
                withContext(NonCancellable) { release(localUrl) }
            }
        }
    }

    private fun release(localUrl: String) {
        val state = P2pStreamingEngine.state.value
        // Only tear the engine down if it is still ours, not already taken by playback.
        if (state.isIdle() || (state as? P2pStreamingState.Streaming)?.localUrl == localUrl ||
            state is P2pStreamingState.Error
        ) {
            P2pStreamingEngine.shutdown()
        }
    }

    private fun P2pStreamingState.isIdle(): Boolean =
        this is P2pStreamingState.Idle || this is P2pStreamingState.Error
}

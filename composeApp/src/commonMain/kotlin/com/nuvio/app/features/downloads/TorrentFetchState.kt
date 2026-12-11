package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Which running torrent downloads are still waiting for their metadata, so the row can say
 * "Fetching metadata" instead of a bare "Connecting". Both platform downloaders feed it through [track].
 */
internal object TorrentFetchState {
    private val _resolving = MutableStateFlow<Set<String>>(emptySet())
    val resolving: StateFlow<Set<String>> = _resolving.asStateFlow()

    fun begin(id: String) = _resolving.update { it + id }

    fun end(id: String) = _resolving.update { it - id }

    /** Marks [id] as resolving while [block] runs; [block] calls its argument once the stream is ready. */
    suspend fun <T> track(id: String, block: suspend (streamReady: () -> Unit) -> T): T {
        begin(id)
        try {
            return block { end(id) }
        } finally {
            end(id)
        }
    }
}

/**
 * What a row says about a torrent's metadata. A running download shows it while its stream is
 * not ready; a queued one only when it would take a free slot as soon as the metadata is in.
 * Queued items waiting behind the limits keep "Queued", their lookup runs quietly.
 */
internal fun isFetchingTorrentMetadata(
    item: DownloadItem,
    prefetching: Boolean,
    resolving: Boolean,
    takesFreeSlot: () -> Boolean,
): Boolean {
    if (!item.isTorrentDownload()) return false
    return when (item.status) {
        DownloadStatus.Downloading -> resolving
        DownloadStatus.Queued -> prefetching && takesFreeSlot()
        else -> false
    }
}

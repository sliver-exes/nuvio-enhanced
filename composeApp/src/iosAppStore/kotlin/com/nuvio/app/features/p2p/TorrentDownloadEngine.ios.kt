package com.nuvio.app.features.p2p

/** The App Store build ships no torrent engine, so there is nothing to download with. */
internal object IosTorrentDownloadEngine {
    val isAvailable: Boolean = false

    val maxParallel: Int = 1

    suspend fun prepare(key: String, request: P2pStreamRequest) {
        throw P2pStreamingException(UNAVAILABLE)
    }

    suspend fun discard(key: String) = Unit

    suspend fun <T> withStream(
        request: P2pStreamRequest,
        preparedKey: String?,
        block: suspend (String) -> T,
    ): T = throw P2pStreamingException(UNAVAILABLE)

    private const val UNAVAILABLE = "Torrent downloads are not available on this platform"
}

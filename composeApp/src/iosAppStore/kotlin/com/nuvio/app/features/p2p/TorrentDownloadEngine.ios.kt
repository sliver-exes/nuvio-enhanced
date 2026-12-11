package com.nuvio.app.features.p2p

/** The App Store build ships no torrent engine, so there is nothing to download with. */
internal actual object IosTorrentDownloadEngine {
    actual val isAvailable: Boolean = false

    actual val maxParallel: Int = 1

    actual suspend fun prepare(key: String, request: P2pStreamRequest) {
        throw P2pStreamingException(UNAVAILABLE)
    }

    actual suspend fun discard(key: String) = Unit

    actual suspend fun <T> withStream(
        request: P2pStreamRequest,
        preparedKey: String?,
        block: suspend (String) -> T,
    ): T = throw P2pStreamingException(UNAVAILABLE)

    private const val UNAVAILABLE = "Torrent downloads are not available on this platform"
}

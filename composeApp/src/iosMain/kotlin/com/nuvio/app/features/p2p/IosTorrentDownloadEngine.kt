package com.nuvio.app.features.p2p

/**
 * The engine torrent downloads run on in the iOS app, a second Nuvio Engine instance next to the
 * one playback owns. Only the full flavor has the native engine; the App Store flavor reports
 * [isAvailable] false and never starts one. The actuals live in the flavor source sets.
 */
internal expect object IosTorrentDownloadEngine {
    /** Whether this build links the native engine, so torrent downloads can run at all. */
    val isAvailable: Boolean

    /** Most torrents that transfer at once; the memory budget of an iPhone allows few. */
    val maxParallel: Int

    /** Fetches the metadata of [request] ahead of its download; [withStream] with the same [key] takes it over. */
    suspend fun prepare(key: String, request: P2pStreamRequest)

    /** Drops what [prepare] kept for [key], if anything. */
    suspend fun discard(key: String)

    /**
     * Starts [request] on the download engine and runs [block] with its loopback URL, then releases it.
     * A torrent prepared under [preparedKey] skips the metadata wait.
     */
    suspend fun <T> withStream(
        request: P2pStreamRequest,
        preparedKey: String?,
        block: suspend (String) -> T,
    ): T
}

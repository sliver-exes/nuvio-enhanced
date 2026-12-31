package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class DownloadPlatformRequest(
    val item: DownloadItem,
) {
    val sourceUrl: String get() = item.sourceUrl
    val sourceHeaders: Map<String, String> get() = item.sourceHeaders
    val destinationFileName: String get() = item.fileName
}

internal interface DownloadsTaskHandle {
    fun cancel()
}

internal object DownloadTorrentStatsStore {
    private val _stats = MutableStateFlow<Map<String, P2pDownloadStreamStats>>(emptyMap())
    val stats: StateFlow<Map<String, P2pDownloadStreamStats>> = _stats.asStateFlow()

    fun update(downloadId: String, stats: P2pDownloadStreamStats) {
        _stats.update { it + (downloadId to stats) }
    }

    fun remove(downloadId: String) {
        _stats.update { it - downloadId }
    }

    private val _queued = MutableStateFlow<Set<String>>(emptySet())
    val queued: StateFlow<Set<String>> = _queued.asStateFlow()

    fun setQueued(downloadId: String, queued: Boolean) {
        _queued.update { if (queued) it + downloadId else it - downloadId }
    }
}

internal expect object DownloadsPlatformDownloader {
    /** Whether cancelling and restarting a running transfer keeps its downloaded bytes. */
    val restartKeepsProgress: Boolean

    /** Whether this platform can fetch a download's file through the P2P engine. */
    val supportsTorrentSource: Boolean

    /** Most torrent downloads that transfer at once on this platform. */
    val maxParallelTorrentDownloads: Int

    /**
     * Fetches a torrent item's metadata before its download starts, so the queue can start whichever
     * item is ready first. Throws when it cannot be had. A no-op where torrents are not supported.
     */
    suspend fun prepareTorrent(item: DownloadItem)

    /** Drops what [prepareTorrent] kept for an item that will not start now. */
    fun discardTorrent(item: DownloadItem)

    fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
        onQueued: () -> Unit,
    ): DownloadsTaskHandle

    fun restoreItem(item: DownloadItem): DownloadItem

    fun pauseRestoredItem(item: DownloadItem)

    fun clearUnfinishedTransfers()

    /** False when a download folder was chosen and cannot be written now (card removed, access revoked). */
    fun downloadFolderAvailable(): Boolean

    /** Deletes kept finished-transfer files that no queued or downloading item in [items] can adopt. */
    fun discardStaleTransferFiles(items: List<DownloadItem>)

    fun removeFile(localFileUri: String?): Boolean

    fun removePartialFile(destinationFileName: String): Boolean

    /**
     * The download's .part file when it is a plain local file a player can read while it grows;
     * null for a download in a chosen folder or one that keeps no .part until it is done.
     */
    fun partialFileLocation(destinationFileName: String): PartialFileLocation?

    /**
     * Called when the user plays a running download: a transfer the platform runs outside the app
     * (iOS background session, whose bytes only reach the .part when it finishes) is moved to the
     * in-app transfer, which appends to the .part as data arrives and resumes from its size.
     */
    fun prepareForLocalPlayback(downloadId: String)

    /** True while [downloadId] runs in a platform background session that keeps its bytes outside the .part (iOS only). */
    fun isBackgroundSessionTransfer(downloadId: String): Boolean

    fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String?

    fun openDownloadsDirectory(): Boolean

    /** Opens the system share sheet for local file URIs without copying them. False when it cannot be shown. */
    fun shareFiles(localFileUris: List<String>): Boolean
}

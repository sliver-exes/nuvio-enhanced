package com.nuvio.app.features.downloads

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.streams.StreamItem
import kotlinx.serialization.Serializable

/** What the P2P engine needs to fetch a download's file; the item's own source URL is a placeholder. */
@Serializable
data class DownloadTorrentSource(
    val infoHash: String,
    val fileIdx: Int? = null,
    val filename: String? = null,
    val trackers: List<String> = emptyList(),
)

internal fun StreamItem.torrentDownloadSource(): DownloadTorrentSource? {
    if (playableDirectUrl != null || !isTorrentStream) return null
    val hash = p2pInfoHash ?: return null
    return DownloadTorrentSource(
        infoHash = hash,
        fileIdx = p2pFileIdx,
        filename = behaviorHints.filename?.trim()?.takeIf { it.isNotEmpty() },
        trackers = p2pTrackers,
    )
}

/** Whether this build can download torrent streams through the P2P engine. */
internal fun torrentDownloadsSupported(): Boolean =
    AppFeaturePolicy.p2pEnabled && DownloadsPlatformDownloader.supportsTorrentSource

internal fun DownloadItem.isTorrentDownload(): Boolean = torrent != null

internal fun StreamItem.isTorrentDownloadCandidate(supported: Boolean = torrentDownloadsSupported()): Boolean =
    supported && torrentDownloadSource() != null

/** The placeholder source URL a torrent download carries, since the real one only exists while it runs. */
internal fun DownloadTorrentSource.placeholderUrl(): String = "torrent://$infoHash"

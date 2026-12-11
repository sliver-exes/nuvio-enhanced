package com.nuvio.app.features.downloads

/** Decides which downloads may run, given the user's concurrency limits and network policy. */
internal data class DownloadQueuePolicy(
    val maxDownloads: Int,
    val maxEpisodesPerShow: Int,
    val maxShows: Int,
    val isNetworkAllowed: Boolean,
    /** Torrents that may transfer at once; the platform's engine decides how many it can carry. */
    val maxTorrentDownloads: Int = MAX_PARALLEL_TORRENT_DOWNLOADS,
) {
    /** Whether a download for [showKey] can start next to [downloading] without exceeding the limits. */
    fun canStart(showKey: String?, downloading: List<DownloadItem>): Boolean {
        if (!isNetworkAllowed) return false
        if (downloading.size >= maxDownloads) return false
        if (showKey == null) return true
        val activeShows = downloading.mapNotNullTo(mutableSetOf()) { it.showKey }
        if (showKey !in activeShows && activeShows.size >= maxShows) return false
        return downloading.count { it.showKey == showKey } < maxEpisodesPerShow
    }

    /**
     * The oldest queued download that may start now, or null when none can. A torrent waits until
     * [isReady] says its metadata is in; the queue moves on to the next item meanwhile.
     */
    fun nextToStart(items: List<DownloadItem>, isReady: (DownloadItem) -> Boolean = { true }): DownloadItem? {
        val downloading = items.filter { it.status == DownloadStatus.Downloading }
        // Torrents share the download engine, which runs a few at a time; the rest wait in the queue.
        val torrentSlotFree = downloading.count { it.isTorrentDownload() } < maxTorrentDownloads
        return items
            .filter { it.status == DownloadStatus.Queued }
            .sortedWith(downloadQueueOrder)
            .firstOrNull {
                canStart(it.showKey, downloading) &&
                    (torrentSlotFree || !it.isTorrentDownload()) &&
                    isReady(it)
            }
    }

    /** Why [item], a queued download, is not starting now; for diagnostics only. */
    fun skipReason(item: DownloadItem, items: List<DownloadItem>, isReady: (DownloadItem) -> Boolean = { true }): String {
        val downloading = items.filter { it.status == DownloadStatus.Downloading }
        return when {
            !isNetworkAllowed -> "network not allowed"
            downloading.size >= maxDownloads -> "total limit"
            item.showKey != null && !canStart(item.showKey, downloading) -> "show limit"
            item.isTorrentDownload() && downloading.count { it.isTorrentDownload() } >= maxTorrentDownloads -> "torrent limit"
            !isReady(item) -> "metadata pending"
            else -> "startable"
        }
    }

    /** Whether [item] would start now if its metadata were in, that is, no limit holds it back. */
    fun takesFreeSlot(item: DownloadItem, items: List<DownloadItem>): Boolean =
        startable(items) { true }.any { it.id == item.id }

    /** Every queued download that may start now, in start order; each start counts against the limits. */
    fun startable(items: List<DownloadItem>, isReady: (DownloadItem) -> Boolean = { true }): List<DownloadItem> {
        val working = items.toMutableList()
        val started = mutableListOf<DownloadItem>()
        while (true) {
            val next = nextToStart(working, isReady) ?: break
            val index = working.indexOfFirst { it.id == next.id }
            if (index < 0) break
            working[index] = next.copy(status = DownloadStatus.Downloading)
            started += next
        }
        return started
    }

    companion object {
        const val MAX_PARALLEL_TORRENT_DOWNLOADS = 3

        /** Most downloads that run at once, whatever the settings say; the rest wait as Queued. */
        const val MAX_ACTIVE_DOWNLOADS = 3

        fun current(): DownloadQueuePolicy {
            DownloadsSettingsRepository.ensureLoaded()
            val limits = DownloadsSettingsRepository.concurrencyLimits.value
            return DownloadQueuePolicy(
                maxDownloads = limits.getValue(DownloadConcurrencyLimit.TotalDownloads).coerceAtMost(MAX_ACTIVE_DOWNLOADS),
                maxEpisodesPerShow = limits.getValue(DownloadConcurrencyLimit.EpisodesPerShow),
                maxShows = limits.getValue(DownloadConcurrencyLimit.ConcurrentShows),
                isNetworkAllowed = isDownloadNetworkAllowed(),
                maxTorrentDownloads = DownloadsPlatformDownloader.maxParallelTorrentDownloads,
            )
        }
    }
}

/** False when the user only allows downloads on Wi-Fi and the device is on mobile data. */
internal fun isDownloadNetworkAllowed(): Boolean {
    DownloadsSettingsRepository.ensureLoaded()
    return DownloadsSettingsRepository.allowMobileDataDownloads.value || DownloadNetworkGuard.transportState.value
}

/** The show an episode download counts against for per-show limits; null for movies. */
internal val DownloadItem.showKey: String?
    get() = parentMetaId.takeIf { isEpisode && it.isNotBlank() }

/** Oldest first; episodes of one batch keep their order. */
internal val downloadQueueOrder: Comparator<DownloadItem> = compareBy<DownloadItem> { it.createdAtEpochMs }
    .thenBy { it.seasonNumber ?: 0 }
    .thenBy { it.episodeNumber ?: 0 }
    .thenBy { it.id }

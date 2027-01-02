package com.nuvio.app.features.downloads

import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.rclone.RcloneNameParser
import com.nuvio.app.features.streams.DOWNLOADED_ADDON_ID
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders

/**
 * The streams a direct-link download lists for itself (fork:hotfix451, issue 451 item 28): for as long as the record
 * exists, its finished file, the file while it is still coming down, and the link it was started from. They sit in the
 * streams page's "Downloaded" group, so they look like the downloaded copy of any title. A download that matched a
 * real title (see [NameLink]) lists them on that title's page too. Pure: the repository and the player are passed in.
 */
internal object ForkOwnSource {
    /** A row for a download that is still running carries this, then the record id, in place of a file address. */
    const val RUNNING_PREFIX = "nuvio-download://"

    /** The record a "play while downloading" row stands for; null for every other stream. */
    fun runningRecordId(stream: StreamItem): String? =
        stream.url?.takeIf { stream.addonId == DOWNLOADED_ADDON_ID && it.startsWith(RUNNING_PREFIX) }?.removePrefix(RUNNING_PREFIX)

    fun isLinkDownload(item: DownloadItem): Boolean = item.parentMetaId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX)

    /** The season and episode the file name of a matched series download carries. */
    private fun episodeOf(item: DownloadItem): Pair<Int, Int>? {
        val parsed = RcloneNameParser.parse(ForkNameArtwork.nameOf(item).orEmpty())
        val season = parsed.season ?: return null
        val episode = parsed.episode ?: return null
        return season to episode
    }

    /** True when [item] is a direct-link download that belongs on the streams page of this title slot. */
    fun belongs(item: DownloadItem, parentMetaId: String, videoId: String, season: Int?, episode: Int?): Boolean {
        if (!isLinkDownload(item)) return false
        if (item.parentMetaId == parentMetaId || item.videoId == videoId) return true
        val linked = item.linkedMetaId?.takeIf { it.isNotBlank() } ?: return false
        if (linked != parentMetaId) return false
        return if (item.linkedMetaType == "series") episodeOf(item) == (season to episode) && season != null else season == null && episode == null
    }

    class Labels(val downloaded: String, val directLink: String, val downloading: String)

    /**
     * The rows of every direct-link record that belongs to the slot, newest record first: its finished file
     * ([localUriOf] gives the address, null when the file is gone), the running file ([canPlayRunning]), its link.
     */
    fun streams(
        items: List<DownloadItem>,
        parentMetaId: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        type: String,
        labels: Labels,
        localUriOf: (DownloadItem) -> String?,
        canPlayRunning: (DownloadItem) -> Boolean = { it.canPlayPartially() },
    ): List<StreamItem> = items
        .filter { belongs(it, parentMetaId, videoId, season, episode) }
        .sortedByDescending { it.updatedAtEpochMs }
        .flatMap { item ->
            val name = item.streamTitle.ifBlank { item.title }
            val size = item.totalBytes?.takeIf { it > 0L } ?: item.downloadedBytes.takeIf { it > 0L }
            val rows = ArrayList<StreamItem>(3)
            if (item.status == DownloadStatus.Completed) {
                localUriOf(item)?.let { uri -> rows += item.toLocalStream(localUri = uri, type = type, providerLabel = labels.downloaded) }
            } else if ((item.status == DownloadStatus.Downloading || item.status == DownloadStatus.Paused) && canPlayRunning(item)) {
                val percent = item.totalBytes?.takeIf { it > 0L }?.let { (item.downloadedBytes.coerceAtLeast(0L) * 100L / it).toInt().coerceIn(0, 100) }
                rows += StreamItem(
                    name = name,
                    title = item.title,
                    description = listOfNotNull(labels.downloading, percent?.let { "$it%" }).joinToString(" "),
                    url = RUNNING_PREFIX + item.id,
                    addonName = labels.downloaded,
                    addonId = DOWNLOADED_ADDON_ID,
                    streamType = type,
                    behaviorHints = StreamBehaviorHints(videoSize = size, filename = item.fileName),
                )
            }
            if (item.sourceUrl.startsWith("http://", ignoreCase = true) || item.sourceUrl.startsWith("https://", ignoreCase = true)) {
                rows += StreamItem(
                    name = name,
                    title = item.title,
                    description = labels.directLink,
                    url = item.sourceUrl,
                    addonName = labels.downloaded,
                    addonId = DOWNLOADED_ADDON_ID,
                    streamType = type,
                    behaviorHints = StreamBehaviorHints(
                        videoSize = size,
                        filename = item.fileName,
                        proxyHeaders = item.sourceHeaders.takeIf { it.isNotEmpty() }?.let { StreamProxyHeaders(request = it) },
                    ),
                )
            }
            rows
        }

    /** Where Downloads > details goes for a direct-link record: the matched title's streams, else the file's own page. */
    class Target(
        val type: String,
        val metaId: String,
        val videoId: String,
        val title: String,
        val season: Int?,
        val episode: Int?,
    )

    fun target(item: DownloadItem): Target {
        val linked = item.linkedMetaId?.takeIf { it.isNotBlank() }
        val type = item.linkedMetaType?.takeIf { it.isNotBlank() } ?: "movie"
        val title = item.linkedTitle?.takeIf { it.isNotBlank() } ?: item.title
        if (linked != null) {
            if (type != "series") return Target(type, linked, linked, title, null, null)
            episodeOf(item)?.let { (s, e) -> return Target(type, linked, "$linked:$s:$e", title, s, e) }
        }
        return Target("movie", item.parentMetaId, item.videoId, item.title, null, null)
    }
}

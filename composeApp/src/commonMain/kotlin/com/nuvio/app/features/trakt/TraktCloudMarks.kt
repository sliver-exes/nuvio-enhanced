package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RcloneKnownFile
import com.nuvio.app.features.rclone.RcloneTracking
import com.nuvio.app.features.tracking.TrackingAnimeIdMapper
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.watched.WatchedItem
import kotlinx.coroutines.CancellationException

private val log = Logger.withTag("TraktCloudMarks")

/** Thrown so the watched sync keeps the batch queued: no session, 401/403, 429 or 5xx. */
internal class TraktPushRetryException(message: String) : Exception(message)

internal fun isRetryableTraktPushStatus(status: Int): Boolean = status == 429 || status >= 500

internal fun isTraktAuthPushStatus(status: Int): Boolean = status == 401 || status == 403

/** True when the batch must stay queued; any other 4xx is permanent and the batch is dropped. */
internal fun traktHistoryPushFailed(status: Int?): Boolean =
    status == null || isRetryableTraktPushStatus(status) || isTraktAuthPushStatus(status)

/**
 * A cloud mark ("rclone:..." id, type "movie" or "cloud") as the matched catalogue title Trakt knows, or null when the
 * file has no imdb/tmdb id (or is an episode without numbers): such a mark stays local.
 */
internal fun cloudWatchedAsCatalogItem(item: WatchedItem, file: RcloneKnownFile): WatchedItem? {
    val ids = file.identity.ids
    val catalogId = ids.imdb?.takeIf { it.startsWith("tt") } ?: ids.tmdb?.let { "tmdb:$it" } ?: return null
    if (file.identity.kind == TrackingMediaKind.MOVIE) {
        return item.copy(id = catalogId, type = "movie", season = null, episode = null, videoId = null)
    }
    val season = item.season ?: file.season ?: 1
    val episode = item.episode ?: file.episode ?: return null
    return item.copy(id = catalogId, type = "series", season = season, episode = episode, videoId = null)
}

/** Cloud marks become the catalogue title, anime ids become IMDb ids; what Trakt cannot name stays local. */
internal suspend fun traktHistoryItems(items: Collection<WatchedItem>): List<WatchedItem> {
    var unresolved = 0
    val resolved = items.mapNotNull { item ->
        val key = RcloneTracking.fileKey(item.id) ?: return@mapNotNull item
        val ref = RcloneItemRef.parse(key)
        val file = RcloneTracking.knownFile(key)
            ?: ref?.let {
                try {
                    RcloneTracking.remember(it.remote, it.path)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                }
                RcloneTracking.knownFile(key)
            }
        file?.let { cloudWatchedAsCatalogItem(item, it) }.also { if (it == null) unresolved += 1 }
    }
    if (unresolved > 0) log.i { "Trakt history: $unresolved cloud mark(s) have no imdb/tmdb id, kept local" }
    return TrackingAnimeIdMapper.toImdbWatchedItems(resolved)
}

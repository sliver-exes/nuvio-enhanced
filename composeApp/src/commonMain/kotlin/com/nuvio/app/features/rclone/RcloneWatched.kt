package com.nuvio.app.features.rclone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository

/** What the watch-progress store says about one cloud file: seen to the end, or part of the way, or not at all. */
internal class CloudWatch(val watched: Boolean, val fraction: Float) {
    val inProgress: Boolean get() = !watched && fraction > 0f

    companion object {
        val None = CloudWatch(watched = false, fraction = 0f)
    }
}

/**
 * Watched ticks and progress bars for cloud rows come from the same stores as every title's: the watch-progress entries
 * and the watched keys. A file plays under one of two ids (opened from Discover, or resumed from Continue Watching),
 * so both are looked up. Pure; the screens feed it the stores' current values.
 */
internal object RcloneWatch {
    fun ids(remote: String, path: String): Pair<String, String> =
        RcloneItemRef(remote, path).encode() to RclonePaths.videoId(remote, path)

    fun resolve(remote: String, path: String, entries: Collection<WatchProgressEntry>, watchedKeys: Set<String>): CloudWatch {
        val (discoverId, cloudId) = ids(remote, path)
        val markedWatched = watchedItemKeys(type = "movie", id = discoverId).any(watchedKeys::contains) ||
            watchedItemKeys(type = CloudLibraryContentType, id = cloudId).any(watchedKeys::contains)
        val mine = entries.filter { it.parentMetaId == discoverId || it.videoId == discoverId || it.parentMetaId == cloudId || it.videoId == cloudId }
        if (markedWatched || mine.any { it.isEffectivelyCompleted }) return CloudWatch(watched = true, fraction = 1f)
        val latest = mine.maxByOrNull { it.lastUpdatedEpochMs } ?: return CloudWatch.None
        return CloudWatch(watched = false, fraction = latest.progressFraction)
    }
}

/** Looks the file up in the live stores; recomposes the row when either store changes. */
internal class CloudWatchLookup(
    private val entries: List<WatchProgressEntry>,
    private val watchedKeys: Set<String>,
) {
    fun of(hit: IndexHit): CloudWatch = RcloneWatch.resolve(hit.remote, hit.path, entries, watchedKeys)
}

@Composable
internal fun rememberCloudWatchLookup(): CloudWatchLookup {
    LaunchedEffect(Unit) {
        WatchProgressRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
    }
    val progress by WatchProgressRepository.uiState.collectAsStateWithLifecycle()
    val watched by WatchedRepository.uiState.collectAsStateWithLifecycle()
    return remember(progress.entries, watched.watchedKeys) { CloudWatchLookup(progress.entries, watched.watchedKeys) }
}

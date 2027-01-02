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

    fun resolve(remote: String, path: String, entries: Collection<WatchProgressEntry>, watchedKeys: Set<String>): CloudWatch =
        resolve(remote, path, entries, watchedKeys, null)

    /**
     * Same answer as the plain [resolve]. With an [index] (built once per progress list) a file costs a few lookups
     * instead of a scan of every progress entry, so a folder of hundreds of files stays cheap on the main thread.
     */
    fun resolve(remote: String, path: String, entries: Collection<WatchProgressEntry>, watchedKeys: Set<String>, index: WatchEntryIndex?): CloudWatch {
        val (discoverId, cloudId) = ids(remote, path)
        val markedWatched = watchedItemKeys(type = "movie", id = discoverId).any(watchedKeys::contains) ||
            watchedItemKeys(type = CloudLibraryContentType, id = cloudId).any(watchedKeys::contains)
        val mine = index?.of(discoverId, cloudId)
            ?: entries.filter { it.parentMetaId == discoverId || it.videoId == discoverId || it.parentMetaId == cloudId || it.videoId == cloudId }
        if (markedWatched || mine.any { it.isEffectivelyCompleted }) return CloudWatch(watched = true, fraction = 1f)
        val latest = mine.maxByOrNull { it.lastUpdatedEpochMs } ?: return CloudWatch.None
        return CloudWatch(watched = false, fraction = latest.progressFraction)
    }
}

/** Progress entries by parent id and by video id: the entries that mention an id without scanning the list. */
internal class WatchEntryIndex(entries: Collection<WatchProgressEntry>) {
    private val byId = HashMap<String, MutableList<WatchProgressEntry>>()

    init {
        for (entry in entries) {
            byId.getOrPut(entry.parentMetaId) { ArrayList(1) }.add(entry)
            if (entry.videoId != entry.parentMetaId) byId.getOrPut(entry.videoId) { ArrayList(1) }.add(entry)
        }
    }

    /** The entries whose parent or video id is [a] or [b], each once. */
    fun of(a: String, b: String): List<WatchProgressEntry> {
        val first = byId[a]
        val second = if (b == a) null else byId[b]
        if (second == null) return first ?: emptyList()
        if (first == null) return second
        val out = LinkedHashSet<WatchProgressEntry>(first)
        out.addAll(second)
        return out.toList()
    }
}

/** Looks the file up in the live stores; recomposes the row when either store changes. */
internal class CloudWatchLookup(
    private val entries: List<WatchProgressEntry>,
    private val watchedKeys: Set<String>,
) {
    private val index: WatchEntryIndex by lazy(LazyThreadSafetyMode.NONE) { WatchEntryIndex(entries) }

    fun of(hit: IndexHit): CloudWatch = RcloneWatch.resolve(hit.remote, hit.path, entries, watchedKeys, index)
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

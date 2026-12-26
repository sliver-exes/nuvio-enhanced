package com.nuvio.app.features.rclone

import com.nuvio.app.core.memory.PlatformMemoryProbe
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Which file comes after the one that is playing. Pure, so it is unit-tested. */
internal object RcloneNextEpisode {
    /**
     * The next episode of [currentPath] among [candidates] (files of the same title from the index, any order): the
     * smallest (season, episode) after the current one, with a file name that carries no season counting as season 1.
     * Several files for that episode (different quality) are told apart by: same folder as the current file, then
     * the same resolution, then the larger file, then the path. Null for a movie or when nothing follows.
     */
    fun pickHit(currentPath: String, candidates: List<IndexHit>): IndexHit? {
        val current = RcloneNameParser.parse(RclonePaths.name(currentPath))
        val currentEpisode = current.episode ?: return null
        val currentKey = orderKey(current.season, currentEpisode)
        val folder = RclonePaths.parent(currentPath)
        val resolution = resolutionOf(current.badges.joinToString(" "))
        val after = candidates.filter { hit ->
            val episode = hit.episode
            hit.path != currentPath && episode != null && orderKey(hit.season, episode) > currentKey
        }
        val nextKey = after.minOfOrNull { orderKey(it.season, it.episode ?: 0) } ?: return null
        return after
            .filter { orderKey(it.season, it.episode ?: 0) == nextKey }
            .sortedWith(
                compareByDescending<IndexHit> { RclonePaths.parent(it.path) == folder }
                    .thenByDescending { resolutionOf(it.badges) == resolution }
                    .thenByDescending { it.size }
                    .thenBy { it.path },
            )
            .first()
    }

    private fun orderKey(season: Int?, episode: Int): Long = (season ?: 1).toLong() * 1_000_000L + episode

    private fun resolutionOf(badges: String): String =
        listOf("2160p", "1080p", "720p", "576p", "480p").firstOrNull { it in badges }.orEmpty()
}

/** When to open the next file: the last minute of the video, or the credits if the file has them marked. */
internal object RclonePreloadPolicy {
    const val LEAD_MS = 60_000L

    /** Phones with less available memory than this do not preload. */
    const val MIN_AVAILABLE_MB = 400

    fun due(positionMs: Long, durationMs: Long, outroStartMs: Long?): Boolean {
        if (durationMs <= 0L || positionMs < 0L) return false
        // A clip shorter than the lead window would preload at once; the marker or the end still has to be near.
        val credits = outroStartMs?.takeIf { it in 1 until durationMs }
        if (credits != null && positionMs >= credits) return true
        return durationMs - positionMs <= LEAD_MS
    }

    fun memoryAllows(availableMb: Int?): Boolean = availableMb == null || availableMb >= MIN_AVAILABLE_MB
}

/**
 * Next-episode preload for cloud files: a short ranged read of the next file through the read-only server, so the
 * server is up, the folder is known to rclone and the connection is open when playback moves on. The read is
 * [WARM_BYTES] long and thrown away; it counts against the same tpslimit as everything else. Not on mobile data and
 * not when memory is short.
 *
 * [nextFile] and [warm] are the generic part (the Discover > Cloud "play next" can call them with any remote and
 * path); [onPlaybackProgress] is the player's trigger.
 */
internal object RclonePreload {
    const val WARM_BYTES = 1024 * 1024
    private const val CANDIDATE_LIMIT = 400

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastTriggered: String? = null

    /** The file after [path] from the local index, or null (a movie, the last episode, or an unindexed folder). */
    suspend fun nextFile(remote: String, path: String): IndexHit? {
        val parsed = RcloneNameParser.parse(RclonePaths.name(path))
        if (parsed.episode == null) return null
        val keys = RcloneStreamMatcher.titleKeys(parsed.title)
        if (keys.isEmpty()) return null
        val (_, byTitle) = RcloneIndexing.candidatesFor(keys, null, listOf(remote), CANDIDATE_LIMIT)
        val sameTitle = byTitle.filter { hit ->
            hit.remote == remote && RcloneNameParser.normalizeTitle(hit.title.orEmpty()) in keys
        }
        return RcloneNextEpisode.pickHit(path, sameTitle)
    }

    /** Reads the first [WARM_BYTES] of [path] through the local server. True when the server answered. */
    suspend fun warm(remote: String, path: String): Boolean {
        val access = RcloneLibrary.fileAccess(remote) ?: return false
        return try {
            val response = httpRequestRaw(
                method = "GET",
                url = RclonePaths.fileUrl(access.baseUrl, path),
                headers = access.headers + ("Range" to "bytes=0-${WARM_BYTES - 1}"),
                body = "",
                maxResponseBodyBytes = WARM_BYTES * 2,
            )
            response.status in 200..299
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Call as the position moves. Does nothing for a file that is not from the cloud, and acts once per file.
     * [outroStartMs] is the credits marker when the player knows one.
     */
    fun onPlaybackProgress(videoId: String?, positionMs: Long, durationMs: Long, outroStartMs: Long?) {
        if (videoId == null || !videoId.startsWith("cloud:rclone:")) return
        if (!RclonePreloadPolicy.due(positionMs, durationMs, outroStartMs)) return
        if (lastTriggered == videoId) return
        lastTriggered = videoId
        val (remote, path) = RclonePaths.parseVideoId(videoId) ?: return
        scope.launch {
            if (!allowed()) return@launch
            val next = nextFile(remote, path) ?: return@launch
            val ok = warm(next.remote, next.path)
            RcloneLog.info("next-episode preload ${if (ok) "done" else "failed"} for ${next.name}")
        }
    }

    /** Warms [path] in the background when the network and memory allow it; for a caller that already knows the next file. */
    fun warmInBackground(remote: String, path: String) {
        scope.launch {
            if (!allowed()) return@launch
            val ok = warm(remote, path)
            RcloneLog.info("next-episode preload ${if (ok) "done" else "failed"} for ${RclonePaths.name(path)}")
        }
    }

    private suspend fun allowed(): Boolean =
        runCatching { DownloadNetworkGuard.isOnWifi() }.getOrDefault(false) &&
            RclonePreloadPolicy.memoryAllows(runCatching { PlatformMemoryProbe.availableMb() }.getOrNull())
}

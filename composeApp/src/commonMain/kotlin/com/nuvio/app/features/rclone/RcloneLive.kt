package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/*
 * Discover > Cloud, folders the index does not hold yet. The folder view reads the index; a folder that is not in it
 * yet (the remote was never indexed, or a run is still going and has not reached the folder) is listed once, live,
 * through RcloneLibrary.listLive (the same operations/list call, timeouts and tpslimit as every other listing). Pure
 * parts here, unit-tested in RcloneLiveTest.
 */

internal object RcloneLiveLogic {
    /**
     * The folder comes from a live listing when the remote's index has no finished run ([runState] is not Idle) and the
     * index holds no row for the folder ([indexHasRows] false). A finished index is authoritative, even for an empty
     * folder, and a folder with rows is shown from them even while a run is still updating the remote.
     */
    fun useLive(runState: IndexRunState, indexHasRows: Boolean): Boolean = runState != IndexRunState.Idle && !indexHasRows

    /** The same order as the index pages ([RcloneSortKey] first, the name as tie-break). */
    val byName: Comparator<String> = compareBy<String> { RcloneSortKey.of(it) }.thenBy { it }

    /** One live listing as the rows the folder view shows: folders and videos in the index's order, excluded paths left out. */
    fun view(remote: String, folder: String, listing: RcloneFolder, excluded: Collection<String>): CloudFolderView {
        val folders = listing.folders.distinct()
            .filterNot { RcloneExclude.isExcluded(RclonePaths.join(folder, it), excluded) }
            .sortedWith(byName)
        val videos = listing.videos.distinctBy { it.name }
            .map { hitFor(remote, RclonePaths.join(folder, it.name), it.size) }
            .filterNot { RcloneExclude.isExcluded(it.path, excluded) }
            .sortedWith(compareBy<IndexHit> { RcloneSortKey.of(it.name) }.thenBy { it.name })
        return CloudFolderView(folders, videos, hasMore = false, liveFrom = remote)
    }

    /** A row for a file seen live: what the indexer would have stored, parsed from the name. */
    fun hitFor(remote: String, path: String, size: Long): IndexHit {
        val name = RclonePaths.name(path)
        val parsed = RcloneNameParser.parse(name)
        return IndexHit(
            remote = remote, path = path, name = name, size = size,
            title = parsed.title, year = parsed.year, season = parsed.season, episode = parsed.episode,
            badges = parsed.badges.joinToString(","),
        )
    }
}

/** Live listings by (remote, folder), least recently used out first. Memory only: nothing here is written to disk. */
internal class RcloneLiveCache(private val capacity: Int = CAPACITY) {
    // Insertion order is use order: a read moves the entry to the end, the first one is the oldest.
    private val entries = LinkedHashMap<String, CloudFolderView>()
    private val lock = SynchronizedObject()

    private fun key(remote: String, path: String) = "$remote\u0000$path"

    fun get(remote: String, path: String): CloudFolderView? = synchronized(lock) {
        val k = key(remote, path)
        val found = entries.remove(k) ?: return@synchronized null
        entries[k] = found
        found
    }

    /** Looks without making the entry recent. */
    fun peek(remote: String, path: String): CloudFolderView? = synchronized(lock) { entries[key(remote, path)] }

    fun put(remote: String, path: String, view: CloudFolderView) {
        synchronized(lock) {
            val k = key(remote, path)
            entries.remove(k)
            entries[k] = view
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }
    }

    fun remove(remote: String, path: String) {
        synchronized(lock) { entries.remove(key(remote, path)) }
    }

    fun clear() = synchronized(lock) { entries.clear() }

    val size: Int get() = synchronized(lock) { entries.size }

    companion object {
        const val CAPACITY = 64
    }
}

internal object RcloneLive {
    val cache = RcloneLiveCache()

    /**
     * The row of a file opened from a live folder, for its title page and stream: the listing's size when that folder is
     * still cached, else only what the name says. Used when the index has no row for the file.
     */
    fun hitFor(ref: RcloneItemRef): IndexHit {
        val cached = cache.peek(ref.remote, RclonePaths.parent(ref.path))?.videos?.firstOrNull { it.path == ref.path }
        return cached ?: RcloneLiveLogic.hitFor(ref.remote, ref.path, -1L)
    }
}

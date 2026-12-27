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
     * The index is a mirror and the source for browsing; a live listing only fills gaps. A folder is read from the index
     * when it was listed OK ([RcloneFolderState.LISTED], see [RcloneIndexStore.folderListed]); a folder that was never
     * listed, is still pending or was skipped is listed live, and a remote that was never indexed is all live. The user's
     * refresh ([force]) always asks the remote, and the answer is written through into the index.
     */
    fun useLive(folderListed: Boolean, force: Boolean = false): Boolean = force || !folderListed

    /** The folder read from the index came out with no folder and no video: ask the remote before saying "No videos here". */
    fun retryLive(fromIndex: CloudFolderView): Boolean = fromIndex.folders.isEmpty() && fromIndex.videos.isEmpty() && !fromIndex.hasMore

    /** One live listing as index rows: videos and subtitles parsed from the name, artwork and .nfo as other files. */
    fun entriesFor(folder: String, listing: RcloneFolder): List<IndexEntry> {
        val out = ArrayList<IndexEntry>()
        listing.files?.let { files ->
            // Every file, as the index run stores them, with the time the listing gave (0 when the backend gave none).
            for (file in files) {
                val path = RclonePaths.join(folder, file.name)
                when (RcloneListing.extension(file.name)) {
                    in RcloneListing.VIDEO_EXTENSIONS -> {
                        val parsed = RcloneNameParser.parse(file.name)
                        out += IndexEntry(
                            path = path, name = file.name, size = file.size, modTimeMs = file.modTimeMs,
                            kind = INDEX_KIND_VIDEO, title = parsed.title, year = parsed.year, season = parsed.season,
                            episode = parsed.episode, badges = parsed.badges.joinToString(","), group = parsed.group,
                        )
                    }
                    in RcloneListing.SUBTITLE_EXTENSIONS -> out += IndexEntry(path, file.name, file.size, file.modTimeMs, INDEX_KIND_SUBTITLE)
                    else -> out += IndexEntry(path, file.name, file.size, file.modTimeMs, INDEX_KIND_OTHER)
                }
            }
            return out
        }
        for (video in listing.videos.distinctBy { it.name }) {
            val parsed = RcloneNameParser.parse(video.name)
            out += IndexEntry(
                path = RclonePaths.join(folder, video.name), name = video.name, size = video.size, modTimeMs = 0L,
                kind = INDEX_KIND_VIDEO, title = parsed.title, year = parsed.year, season = parsed.season, episode = parsed.episode,
                badges = parsed.badges.joinToString(","), group = parsed.group,
            )
        }
        for (name in listing.subtitles.distinct()) out += IndexEntry(RclonePaths.join(folder, name), name, 0L, 0L, INDEX_KIND_SUBTITLE)
        for (name in (listing.images + listing.nfos).distinct()) out += IndexEntry(RclonePaths.join(folder, name), name, 0L, 0L, INDEX_KIND_OTHER)
        return out
    }

    /** The live call failed: the folder's index rows are shown (marked as saved) instead of the error when there are any. */
    fun fallBackToIndex(indexHasRows: Boolean): Boolean = indexHasRows

    /** The same order as the index pages ([RcloneSortKey] first, the name as tie-break). */
    val byName: Comparator<String> = compareBy<String> { RcloneSortKey.of(it) }.thenBy { it }

    /** One live listing as the rows the folder view shows: folders and videos in the index's order, excluded paths left out. */
    fun view(remote: String, folder: String, listing: RcloneFolder, excluded: Collection<String>): CloudFolderView {
        val allFolders = listing.folders.distinct()
        val folders = allFolders
            .filterNot { RcloneExclude.isExcluded(RclonePaths.join(folder, it), excluded) }
            .sortedWith(byName)
        val videoRows = listing.videos.distinctBy { it.name }
            .map { hitFor(remote, RclonePaths.join(folder, it.name), it.size) }
        // The archives of the folder, from the listing's every-file list (absent in an older cache file).
        val archiveRows = listing.files.orEmpty()
            .filter { RcloneArchiveRows.isArchive(it.name) }
            .distinctBy { it.name }
            .map { hitFor(remote, RclonePaths.join(folder, it.name), it.size) }
        val allVideos = videoRows + archiveRows
        val videos = allVideos
            .filterNot { RcloneExclude.isExcluded(it.path, excluded) }
            .sortedWith(compareBy<IndexHit> { RcloneSortKey.of(it.name) }.thenBy { it.name })
        val hidden = (allFolders.size - folders.size) + (allVideos.size - videos.size)
        return CloudFolderView(folders, videos, hasMore = false, liveFrom = remote, hiddenExcluded = hidden)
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

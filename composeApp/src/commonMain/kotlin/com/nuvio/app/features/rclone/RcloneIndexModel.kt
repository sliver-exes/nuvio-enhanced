package com.nuvio.app.features.rclone

internal const val INDEX_KIND_VIDEO = 0
internal const val INDEX_KIND_SUBTITLE = 1

/** One indexed file: a video or a sidecar subtitle, with what the file name says already parsed. */
internal class IndexEntry(
    /** Path from the remote's root, "Movies/2019/Film.mkv". */
    val path: String,
    val name: String,
    val size: Long,
    val modTimeMs: Long,
    val kind: Int,
    val title: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val badges: String = "",
    val group: String? = null,
    val parserVersion: Int = RcloneNameParser.VERSION,
)

/** One folder still to be listed. [recursive] folders are listed as a slice of several levels; the others one level. */
internal class CrawlTask(val id: Long, val path: String, val recursive: Boolean)

/** What one listing returned: files to index, the folders to visit next, and how many raw entries came back. */
internal class IndexPage(
    val entries: List<IndexEntry>,
    val folders: List<String>,
    val rawCount: Int = 0,
    /** Size of the answer in characters when it was over [RcloneIndexListing.MAX_JSON_CHARS] and was not parsed; else 0. */
    val oversizeChars: Int = 0,
) {
    val oversize: Boolean get() = oversizeChars > 0
}

/** A folder the indexer skipped because its listing was too large to read safely. Shown in Remote health. */
internal class IndexWarning(val remote: String, val path: String, val chars: Long, val atMs: Long)

internal class IndexCommit(val added: Int, val changed: Int)

internal enum class IndexRunState { None, Running, Idle }

internal class IndexStatus(
    val state: IndexRunState,
    val run: Long,
    /** Epoch ms of the last run that finished, or 0. */
    val lastCompleteMs: Long,
    /** Video files in the index for the remote. */
    val files: Long,
    val pendingFolders: Long,
)

internal class IndexHit(
    val remote: String,
    val path: String,
    val name: String,
    val size: Long,
    val title: String?,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val badges: String,
    /** The title this file was matched to by the on-the-fly lookup (see [RcloneMatchId]); null when unmatched or not read. */
    val matchId: String? = null,
)

/** The direct contents of one indexed folder: sub-folders that hold videos (names only) and the videos right in it. */
internal class IndexChildren(val folders: List<String>, val videos: List<IndexHit>)

/** How an incoming listing row relates to what the index already holds. */
internal enum class IndexChange { Added, Changed, Unchanged }

internal object RcloneIndexDiff {
    /** Size, modification time or the parser's rules changed, or the row is new. */
    fun classify(existing: IndexEntry?, incoming: IndexEntry): IndexChange = when {
        existing == null -> IndexChange.Added
        existing.size != incoming.size ||
            existing.modTimeMs != incoming.modTimeMs ||
            existing.parserVersion != incoming.parserVersion ||
            existing.kind != incoming.kind -> IndexChange.Changed
        else -> IndexChange.Unchanged
    }
}

/** When the background recheck is due: a finished index older than 24 hours. */
internal object RcloneIndexPolicy {
    const val RECHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    fun isDue(status: IndexStatus, nowMs: Long): Boolean = when (status.state) {
        IndexRunState.None -> false
        // A run that was cut short is always due: it resumes from its checkpoint.
        IndexRunState.Running -> true
        IndexRunState.Idle -> status.lastCompleteMs <= 0 || nowMs - status.lastCompleteMs >= RECHECK_INTERVAL_MS
    }
}

/** Which folders a recheck lists again: folders that changed in the last 30 days daily, older ones weekly. */
internal object RcloneFolderPolicy {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val RECENT_WINDOW_MS = 30 * DAY_MS
    const val OLD_INTERVAL_MS = 7 * DAY_MS

    /** How long a folder may go unlisted, by when it last changed. */
    fun intervalMs(changedMs: Long, nowMs: Long): Long =
        if (nowMs - changedMs < RECENT_WINDOW_MS) DAY_MS else OLD_INTERVAL_MS

    fun isDue(checkedMs: Long, changedMs: Long, nowMs: Long): Boolean = nowMs - checkedMs >= intervalMs(changedMs, nowMs)
}

/**
 * Where the index lives. All calls are blocking and are made off the main thread. A run is a checkpointed walk:
 * rows are stamped with the run number as they arrive, and [finish] deletes the rows of the remote that no run
 * stamp reached, which is the diff against the previous state.
 */
internal interface RcloneIndexStore {
    fun status(remote: String): IndexStatus

    /** Starts a new run (dropping the old folder queue) and queues the root folder. Returns the run number. */
    fun beginRun(remote: String, nowMs: Long): Long

    /** Marks [path] done, writes its rows in one transaction and queues [folders] (path, recursive). */
    fun commit(remote: String, run: Long, task: CrawlTask, entries: List<IndexEntry>, folders: List<Pair<String, Boolean>>): IndexCommit

    fun nextTask(remote: String, run: Long): CrawlTask?

    /** Deletes the rows no listing of [run] reached and marks the run complete. Returns how many went. */
    fun finish(remote: String, run: Long, nowMs: Long): Int

    fun search(query: String, remotes: Collection<String>, limit: Int): List<IndexHit>

    /**
     * Candidate video rows whose normalised title is one of [titleKeys] (an indexed equality lookup, never a scan),
     * or whose matched id is [matchId]. The caller decides which candidates really fit.
     */
    fun candidates(titleKeys: Collection<String>, matchId: String?, remotes: Collection<String>, limit: Int): List<IndexHit> = emptyList()

    /**
     * The videos the last index run that added any file brought in, newest file first, across [remotes]. Only runs
     * that added something replace the list, so it stays until a later run adds more.
     */
    fun recentlyAdded(remotes: Collection<String>, limit: Int): List<IndexHit> = emptyList()

    /** One page of the video files of [remote], newest first (the catalogue of that remote). */
    fun recentVideos(remote: String, offset: Int, limit: Int): List<IndexHit> = emptyList()

    /**
     * The folder [folder] of [remote] ("" is the root) as the index knows it, without asking the remote: its videos,
     * and the names of the sub-folders that have a video somewhere below. At most [limit] of each.
     */
    fun children(remote: String, folder: String, limit: Int): IndexChildren = IndexChildren(emptyList(), emptyList())

    /** One page of the videos right in [folder], ordered by path: [limit] rows from [offset]. */
    fun childVideos(remote: String, folder: String, offset: Int, limit: Int): List<IndexHit> =
        children(remote, folder, offset + limit).videos.sortedBy { it.path }.drop(offset).take(limit)

    /** One page of the names of the sub-folders of [folder] that hold a video, ordered by name. */
    fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> =
        children(remote, folder, offset + limit).folders.sorted().drop(offset).take(limit)

    /**
     * [childFolders] and [childVideos] narrowed to the names that contain [key] (see [RcloneFolderFilter.sqlKey]),
     * in the same order, so paging stays right while a filter is on.
     */
    fun filteredChildFolders(remote: String, folder: String, key: String, offset: Int, limit: Int): List<String> =
        childFolders(remote, folder, 0, FILTER_SCAN_LIMIT).filter { RcloneFolderFilter.sqlMatches(it, key) }.drop(offset).take(limit)

    fun filteredChildVideos(remote: String, folder: String, key: String, offset: Int, limit: Int): List<IndexHit> =
        childVideos(remote, folder, 0, FILTER_SCAN_LIMIT).filter { RcloneFolderFilter.sqlMatches(it.name, key) }.drop(offset).take(limit)

    /** How many sub-folders and videos of [folder] match [key] (an empty key counts all of them). */
    fun countChildren(remote: String, folder: String, key: String): Pair<Int, Int> =
        filteredChildFolders(remote, folder, key, 0, FILTER_SCAN_LIMIT).size to
            filteredChildVideos(remote, folder, key, 0, FILTER_SCAN_LIMIT).size

    /** Videos in [folder] or anywhere below it whose name contains [key], in folder then natural order. Index only. */
    fun videosUnder(remote: String, folder: String, key: String, limit: Int): List<IndexHit> = emptyList()

    /** The indexed video at [path] of [remote], or null. */
    fun video(remote: String, path: String): IndexHit? = null

    /** Names of the indexed subtitle files in [folder] of [remote] that start with [namePrefix]. */
    fun subtitleNames(remote: String, folder: String, namePrefix: String): List<String> = emptyList()

    /** Remotes that have an index (or a run under way). */
    fun remotes(): List<String>

    fun clear(remote: String)

    /** Size of the index file in bytes (pages in use times page size); 0 when unknown. */
    fun sizeBytes(): Long = 0L

    /**
     * True when [path] (and everything below it) must be listed in a recheck: some folder in that subtree is due
     * under [RcloneFolderPolicy], or the subtree was never listed. Stores without folder state always say true.
     */
    fun subtreeDue(remote: String, path: String, nowMs: Long): Boolean = true

    /** Keeps the rows below [path] alive for [run] without listing them, and closes [task]. */
    fun skip(remote: String, run: Long, task: CrawlTask, path: String) = Unit

    /** Remembers that the listing of [path] was too large to read (see [IndexWarning]). */
    fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long) = Unit

    fun warnings(remote: String): List<IndexWarning> = emptyList()

    /**
     * Records which title a file was matched to ([matchId], see [RcloneMatchId]): the file itself, and the other
     * rows of the remote with the same parsed title and year. Rows that already carry an id keep it unless [replace].
     * Default does nothing so stores that do not keep ids need no change.
     */
    fun setMatch(remote: String, path: String, normTitle: String, year: Int?, matchId: String, replace: Boolean) = Unit

    fun close()
}

/** How long ago an index finished, in the unit the status line shows. */
internal sealed interface RcloneIndexAge {
    data object Now : RcloneIndexAge

    data class Minutes(val value: Int) : RcloneIndexAge

    data class Hours(val value: Int) : RcloneIndexAge

    data class Days(val value: Int) : RcloneIndexAge

    companion object {
        fun of(ageMs: Long): RcloneIndexAge {
            val minutes = (ageMs.coerceAtLeast(0) / 60_000).toInt()
            return when {
                minutes < 1 -> Now
                minutes < 60 -> Minutes(minutes)
                minutes < 60 * 48 -> Hours(minutes / 60)
                else -> Days(minutes / (60 * 24))
            }
        }
    }
}

/** The most rows the default in-memory filter looks through. */
internal const val FILTER_SCAN_LIMIT = 1_000_000

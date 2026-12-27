package com.nuvio.app.features.rclone

internal const val INDEX_KIND_VIDEO = 0
internal const val INDEX_KIND_SUBTITLE = 1

/** Any other file. Stored for the offline folder view; search, titles and "new" only ever read videos. */
internal const val INDEX_KIND_OTHER = 2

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
internal class CrawlTask(
    val id: Long,
    val path: String,
    /** A slice of [RcloneIndexListing.SLICE_DEPTH] levels below [path]. */
    val recursive: Boolean,
    /** The whole subtree below [path] in one recursive call (the ListR strategy). */
    val subtree: Boolean = false,
)

/** What one listing returned: files to index, the folders to visit next, and how many raw entries came back. */
internal class IndexPage(
    val entries: List<IndexEntry>,
    val folders: List<String>,
    val rawCount: Int = 0,
    /** Size of the answer in characters when it was over [RcloneIndexListing.MAX_JSON_CHARS] and was not parsed; else 0. */
    val oversizeChars: Int = 0,
    /**
     * Folders below the listed one whose content is complete in this answer (their children are in it too), as full
     * paths. The cut folders of a slice are not here: they are [folders], still to be listed.
     */
    val listed: List<String> = emptyList(),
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
    /** Folders that are not listed OK: waiting for their listing or skipped (see [RcloneFolderState]). */
    val leftFolders: Long = 0,
    /** Epoch ms the last run ended, complete or not; 0 when none did. */
    val lastFinishMs: Long = 0,
)

/** Per-folder state of the mirror: a folder is browsed from the index only when it is [LISTED]. */
internal object RcloneFolderState {
    const val LISTED = 0
    const val PENDING = 1
    const val SKIPPED = 2

    // Why a folder was skipped ([IndexWarning] codes map to these).
    const val REASON_ERROR = 1
    const val REASON_TIMEOUT = 2
    const val REASON_OVERSIZE = 3

    fun reason(warningChars: Long): Int = when {
        warningChars > 0 -> REASON_OVERSIZE
        warningChars == RcloneIndexWarnings.UNREADABLE -> REASON_ERROR
        else -> REASON_TIMEOUT
    }
}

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

/**
 * A combine, alias or union remote and the remotes it is built from list the same file twice, at two paths. Search and
 * Titles show a file once: hits with the same name and size are one file, and the one kept is on the first of [order]
 * (the active remotes in their order); among hits on the same remote the first one stays. Browsing is not affected.
 */
internal object RcloneIndexDedupe {
    fun byNameAndSize(hits: List<IndexHit>, order: List<String>): List<IndexHit> {
        if (hits.size < 2) return hits
        val rank = HashMap<String, Int>()
        order.forEachIndexed { i, remote -> rank.getOrPut(remote) { i } }
        fun rankOf(hit: IndexHit) = rank[hit.remote] ?: Int.MAX_VALUE
        val best = HashMap<Pair<String, Long>, IndexHit>()
        for (hit in hits) {
            val key = hit.name to hit.size
            val kept = best[key]
            if (kept == null || rankOf(hit) < rankOf(kept)) best[key] = hit
        }
        // Each group sits where its first member was, so the order of the answer (relevance, newest first) holds.
        val placed = HashSet<Pair<String, Long>>()
        return hits.mapNotNull { hit ->
            val key = hit.name to hit.size
            if (placed.add(key)) best.getValue(key) else null
        }
    }
}

/** Dedupe for the cloud library: the same name and size on two remotes is one file, but two folders of one remote keep both ("Episode 01.mkv" in each season). */
internal fun RcloneIndexDedupe.acrossRemotes(hits: List<IndexHit>, order: List<String>): List<IndexHit> {
    if (hits.size < 2) return hits
    val rank = HashMap<String, Int>()
    order.forEachIndexed { i, remote -> rank.getOrPut(remote) { i } }
    fun rankOf(hit: IndexHit) = rank[hit.remote] ?: Int.MAX_VALUE
    val best = HashMap<Pair<String, Long>, Int>()
    for (hit in hits) {
        val key = hit.name to hit.size
        val r = rankOf(hit)
        val kept = best[key]
        if (kept == null || r < kept) best[key] = r
    }
    return hits.filter { rankOf(it) <= best.getValue(it.name to it.size) }
}

/** The direct contents of one indexed folder: sub-folders that hold videos (names only) and the videos right in it. */
internal class IndexChildren(val folders: List<String>, val videos: List<IndexHit>)

/** How an incoming listing row relates to what the index already holds. */
internal enum class IndexChange { Added, Changed, Unchanged }

internal object RcloneIndexDiff {
    /** Size, modification time or the parser's rules changed, or the row is new. */
    fun classify(existing: IndexEntry?, incoming: IndexEntry): IndexChange = when {
        existing == null -> IndexChange.Added
        existing.size != incoming.size ||
            // A time of 0 is "not read" (a backend where reading it is slow, see RcloneFeatures.skipModTime), not a change.
            (incoming.modTimeMs != 0L && existing.modTimeMs != incoming.modTimeMs) ||
            existing.parserVersion != incoming.parserVersion ||
            existing.kind != incoming.kind -> IndexChange.Changed
        else -> IndexChange.Unchanged
    }
}

/** When the background recheck is due: a finished index older than 24 hours. */
internal object RcloneIndexPolicy {
    const val RECHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    /** A run that left folders out is tried again after this, not after a day. */
    const val INCOMPLETE_RETRY_MS = 30L * 60 * 1000

    fun isDue(status: IndexStatus, nowMs: Long): Boolean = when (status.state) {
        IndexRunState.None -> false
        // A run that was cut short is always due: it resumes from its checkpoint.
        IndexRunState.Running -> true
        IndexRunState.Idle ->
            status.lastCompleteMs <= 0 || nowMs - status.lastCompleteMs >= RECHECK_INTERVAL_MS ||
                (status.leftFolders > 0 && nowMs - status.lastFinishMs >= INCOMPLETE_RETRY_MS)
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

    /** First wait before a skipped folder that may pass (a timeout, a server error) is listed again; it doubles per attempt. */
    const val RETRY_BASE_MS = 30L * 60 * 1000

    /** The doubling stops here, so the shift in SQL stays small; 30 min * 2^9 is already past the weekly cap. */
    const val RETRY_MAX_SHIFT = 9

    /**
     * How long a folder that was skipped waits before the next recheck lists it again. [attempts] counts the failed
     * tries so far (1 after the first). A timeout or server error backs off 30 min, 1 h, 2 h ... up to a week; a folder
     * that cannot be read for good (access denied) or is too large is tried weekly.
     */
    fun retryAfterMs(reason: Int, attempts: Long): Long =
        if (reason == RcloneFolderState.REASON_TIMEOUT) {
            minOf(OLD_INTERVAL_MS, RETRY_BASE_MS shl (attempts - 1).coerceIn(0L, RETRY_MAX_SHIFT.toLong()).toInt())
        } else {
            OLD_INTERVAL_MS
        }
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
    fun commit(
        remote: String,
        run: Long,
        task: CrawlTask,
        entries: List<IndexEntry>,
        folders: List<Pair<String, Boolean>>,
        /** Folders whose content is complete in this answer ([IndexPage.listed]); they are marked listed OK. */
        listed: List<String> = emptyList(),
        /** The queued [folders] are whole-subtree tasks (the ListR strategy). */
        subtree: Boolean = false,
    ): IndexCommit

    fun nextTask(remote: String, run: Long): CrawlTask?

    /** Up to [limit] open tasks, oldest first (the first is [nextTask]). A store without a queue of its own answers with one. */
    fun nextTasks(remote: String, run: Long, limit: Int): List<CrawlTask> = listOfNotNull(nextTask(remote, run)).take(limit)

    /** Deletes the rows no listing of [run] reached and marks the run complete. Returns how many went. */
    fun finish(remote: String, run: Long, nowMs: Long, complete: Boolean = true): Int

    /** Folders of [remote] that are not listed OK (pending or skipped). */
    fun leftFolders(remote: String): Long = 0L

    /**
     * True when [folder] ("" is the root) of [remote] was listed OK, so the index holds all of it. The browse view reads
     * the index only for such folders and lists everything else live.
     */
    fun folderListed(remote: String, folder: String): Boolean = false

    /**
     * Write-through: a live listing of [folder] succeeded. Upserts its files and sub-folders, marks it listed OK and
     * its sub-folders pending when they are new. Safe next to a running index run: rows are upserts, and a task of
     * the run for this folder is closed by the run's own commit when it reaches it.
     */
    fun recordLive(remote: String, folder: String, entries: List<IndexEntry>, subfolders: List<String>, nowMs: Long) = Unit

    /** True when the folder was listed OK no longer than [maxAgeMs] ago, so a run can treat it as done. */
    fun folderFresh(remote: String, folder: String, nowMs: Long, maxAgeMs: Long): Boolean = false

    fun search(query: String, remotes: Collection<String>, limit: Int): List<IndexHit>

    /**
     * [search] limited to the files in [folder] of the remotes or below it ("" is the whole remote). The folder is a path
     * prefix with a boundary: "Shows" holds "Shows/a.mkv" and not "Shows2/a.mkv". The default filters [search]; a store
     * with SQL overrides it so the limit applies after the scope.
     */
    fun searchUnder(query: String, remotes: Collection<String>, folder: String, limit: Int): List<IndexHit> =
        if (folder.isEmpty()) search(query, remotes, limit)
        else search(query, remotes, limit * UNDER_OVERFETCH).filter { it.path.startsWith("$folder/") }.take(limit)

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
    fun childVideos(remote: String, folder: String, offset: Int, limit: Int, archives: Boolean = false): List<IndexHit> =
        children(remote, folder, offset + limit).videos.sortedBy { it.path }.drop(offset).take(limit)

    /** One page of the names of the sub-folders of [folder] that hold a video, ordered by name. */
    fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> =
        children(remote, folder, offset + limit).folders.sorted().drop(offset).take(limit)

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

    /**
     * Remembers that [path] was left out of the run (see [IndexWarning]): [chars] is the size of an answer that was too
     * large to read, or one of the negative [RcloneIndexWarnings] codes for a folder that could not be listed. The
     * folder is due again after [RcloneFolderPolicy.retryAfterMs].
     */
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

/** The default [RcloneIndexStore.searchUnder] reads this many times the wanted rows before it filters. */
private const val UNDER_OVERFETCH = 20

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

/** The folder scope of [RcloneIndexStore.searchUnder] as the bounds of a binary range over the folder column. */
internal object RcloneFolderScope {
    /**
     * The folders strictly below [folder] are the paths in [from, to): they start with "folder/" and end below the greatest
     * code point. Case matters ("Shows" is not "shows") and no character of the name is special; "Shows2/" is outside.
     */
    fun below(folder: String): Pair<String, String> = "$folder/" to "$folder/" + RcloneIndexDb.PATH_RANGE_END

}

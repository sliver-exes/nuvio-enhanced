package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The only remote calls the indexer makes. The real one goes through [RcloneBridge], so the allowlist applies. */
internal interface RcloneIndexSource {
    /** One folder: one level ([recursive] false) or a slice of [RcloneIndexListing.SLICE_DEPTH] levels below it. */
    suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage
}

internal class IndexProgress(val remote: String, val files: Long, val pendingFolders: Long)

internal class IndexRunResult(
    val completed: Boolean,
    val added: Int,
    val changed: Int,
    val removed: Int,
    val folders: Int,
    val durationMs: Long,
    /** Subtrees a recheck left alone because nothing in them was due. */
    val skippedSubtrees: Int = 0,
    /** Folders skipped for being too large to read. */
    val oversizeFolders: Int = 0,
    /** The root listing returned no entry of any kind (no folders, no files, before exclusions). */
    val rootEmpty: Boolean = false,
    /** Folders left out because they could not be listed (access denied, timeouts); each has a warning. */
    val failedFolders: Int = 0,
)

/** Codes of [IndexWarning.chars] below zero: the folder could not be listed (above zero it is the size of an answer too big to read). */
internal object RcloneIndexWarnings {
    /** Access denied or a folder rclone cannot read for good; its rows are kept as they were. */
    const val UNREADABLE = -1L

    /** Timed out or failed for a reason that may pass; the next recheck lists it again. */
    const val RETRY_LATER = -2L
}

/**
 * Builds or rechecks the index of one remote, in checkpointed steps: a killed or cancelled run continues with the
 * folders that were still queued. Below the root the tree is cut into slices of a few levels, one call each, so no
 * answer ever holds more than a slice. A listing that comes back too wide ([RcloneIndexListing.WIDE_PAGE]) sends
 * its folders down one level at a time instead, and they go back to slices as soon as a listing is narrow again.
 * Up to [concurrency] list calls are in flight at once; the rclone transactions-per-second limit applies to all of
 * them together, as everywhere else. Only this coroutine writes to the store, one finished listing at a time, so a
 * folder is checkpointed only after its answer was committed.
 *
 * One folder that cannot be listed does not end the run: it is recorded as a warning and skipped (its old rows
 * stay, see [RcloneIndexStore.skip]). The run stops only for a root that fails, a dead sign-in, no network, or
 * [MAX_CONSECUTIVE_RETRYABLE] folders in a row that failed for a reason that may be a dead remote.
 */
internal class RcloneIndexer(
    private val store: RcloneIndexStore,
    private val source: RcloneIndexSource,
    private val now: () -> Long,
) {
    private val log = Logger.withTag("RcloneIndex")

    /** Folders to leave out, per remote (the Exclude setting). Not listed, and their rows are not stamped, so a run drops them. */
    var excluded: (String) -> Collection<String> = { emptyList() }

    /**
     * Folders of a remote that another selected remote already indexes (see [RcloneUpstreams.covered]); "" is the whole
     * remote. Left out like [excluded] folders, so the same files are not indexed and listed twice.
     */
    var covered: (String) -> Collection<String> = { emptyList() }

    /** List calls in flight at once. */
    var concurrency: Int = RcloneIndexListing.CONCURRENCY

    private sealed interface Outcome {
        class Listed(val task: CrawlTask, val page: IndexPage) : Outcome

        /** The folder could not be listed; the run goes on without it. [permanent] is for good (access denied), else it may pass. */
        class GaveUp(val task: CrawlTask, val error: Exception, val permanent: Boolean) : Outcome

        /** The run ends with [error]. */
        class Abort(val error: Throwable) : Outcome
    }

    suspend fun run(remote: String, full: Boolean = true, onProgress: (IndexProgress) -> Unit = {}): IndexRunResult {
        val startedMs = now()
        val status = store.status(remote)
        val resume = status.state == IndexRunState.Running
        val run = if (resume) status.run else store.beginRun(remote, startedMs)
        var added = 0
        var changed = 0
        var folderCount = 0
        var skipped = 0
        var warned = 0
        var failed = 0
        var rootEmpty = false
        var retryable = 0
        val coveredPaths = covered(remote)
        val wholeRemoteCovered = "" in coveredPaths
        val skip = excluded(remote) + coveredPaths
        fun isSkipped(path: String) = wholeRemoteCovered || RcloneExclude.isExcluded(path, skip)

        suspend fun listOnce(task: CrawlTask, recursive: Boolean): IndexPage = try {
            source.list(remote, task.path, recursive).let {
                IndexPage(RcloneExclude.filterEntries(it.entries, skip), RcloneExclude.filterFolders(it.folders, skip), it.rawCount, it.oversizeChars)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (task.path.isEmpty() || !isMissingFolder(e)) throw e
            IndexPage(emptyList(), emptyList())
        }

        // Lists one task, with the fallbacks, and never throws but for cancellation: every failure is an Outcome.
        suspend fun attempt(task: CrawlTask): Outcome {
            if (isSkipped(task.path)) return Outcome.Listed(task, IndexPage(emptyList(), emptyList()))
            var task2 = task
            var page = IndexPage(emptyList(), emptyList())
            try {
                page = try {
                    listOnce(task, task.recursive)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (task.path.isEmpty() || isFatal(e)) return Outcome.Abort(e)
                    if (!task.recursive) return Outcome.GaveUp(task, e, isPermanent(e))
                    // A slice that failed (a timeout, or one folder inside it that rclone cannot read) is tried once
                    // more one level deep, like an oversize one: the folders below it then go on as tasks of their own.
                    log.i { "slice of '${task.path}' on $remote failed (${e.message}); listing one level instead" }
                    task2 = CrawlTask(task.id, task.path, false)
                    listOnce(task2, false)
                }
                if (page.oversize && task.recursive && task2 === task) {
                    // The slice is too big to read: its top folder alone, one level, may still fit.
                    task2 = CrawlTask(task.id, task.path, false)
                    page = listOnce(task2, false)
                }
            } catch (e: CancellationException) {
                return Outcome.Abort(e)
            } catch (e: Exception) {
                return if (isFatal(e)) Outcome.Abort(e) else Outcome.GaveUp(task2, e, isPermanent(e))
            }
            return Outcome.Listed(task2, page)
        }

        coroutineScope {
            val results = Channel<Pair<Long, Outcome>>(Channel.UNLIMITED)
            val inflight = HashSet<Long>()
            while (true) {
                ensureActive()
                var fresh = false
                var open = 0
                if (inflight.size < concurrency) {
                    val tasks = store.nextTasks(remote, run, concurrency + inflight.size).filter { it.id !in inflight }
                    open = tasks.size
                    for (task in tasks) {
                        if (inflight.size >= concurrency) break
                        // A recheck leaves a subtree alone when no folder in it is due; "Index now" (full) lists everything.
                        if (!full && !store.subtreeDue(remote, task.path, startedMs)) {
                            store.skip(remote, run, task, task.path)
                            skipped++
                            fresh = true
                            continue
                        }
                        inflight += task.id
                        launch { results.send(task.id to attempt(task)) }
                        fresh = true
                    }
                }
                if (inflight.isEmpty()) {
                    // Only skipped tasks this round: ask again. Nothing open at all: the queue is empty.
                    if (open > 0 && fresh) continue
                    break
                }
                val (id, outcome) = results.receive()
                inflight -= id
                when (outcome) {
                    is Outcome.Abort -> throw outcome.error
                    is Outcome.GaveUp -> {
                        val task = outcome.task
                        log.w { "folder '${task.path}' of $remote left out: ${outcome.error.message?.take(200)}" }
                        store.recordWarning(
                            remote, task.path,
                            if (outcome.permanent) RcloneIndexWarnings.UNREADABLE else RcloneIndexWarnings.RETRY_LATER,
                            now(), retryLater = !outcome.permanent,
                        )
                        store.skip(remote, run, task, task.path)
                        failed++
                        // Several in a row that may pass (timeouts, server errors) look like a dead remote, not bad folders.
                        if (!outcome.permanent && ++retryable >= MAX_CONSECUTIVE_RETRYABLE) throw outcome.error
                    }
                    is Outcome.Listed -> {
                        retryable = 0
                        val task2 = outcome.task
                        val page = outcome.page
                        if (page.oversize) {
                            store.recordWarning(remote, task2.path, page.oversizeChars.toLong(), now())
                            store.skip(remote, run, task2, task2.path)
                            warned++
                            continue
                        }
                        // The root is listed one level deep first. A narrow listing sends its folders on as slices, a wide one
                        // as one-level walks, which keeps every later answer small.
                        if (task2.path.isEmpty() && page.rawCount == 0 && !wholeRemoteCovered) rootEmpty = true
                        val sliceNext = page.rawCount <= RcloneIndexListing.WIDE_PAGE
                        val next = page.folders.map { it to sliceNext }
                        val commit = store.commit(remote, run, task2, page.entries, next)
                        added += commit.added
                        changed += commit.changed
                        folderCount++
                        val current = store.status(remote)
                        onProgress(IndexProgress(remote, current.files, current.pendingFolders))
                    }
                }
            }
        }
        val removed = store.finish(remote, run, now())
        val done = store.status(remote)
        onProgress(IndexProgress(remote, done.files, 0))
        return IndexRunResult(true, added, changed, removed, folderCount, now() - startedMs, skipped, warned, rootEmpty, failed)
    }

    // The whole remote is down or its sign-in is dead: every other folder would fail the same way, so the run stops
    // (and resumes where it was). The root is not here: it is handled by its caller (it cannot be skipped).
    private fun isFatal(e: Exception): Boolean =
        RcloneHealthLogic.classify(e.message) == RemoteHealthKind.AuthExpired || isOffline(e)

    private fun isOffline(e: Exception): Boolean {
        val text = e.message.orEmpty().lowercase()
        return OFFLINE_HINTS.any { it in text }
    }

    // Will listing this folder fail the same way next time: access denied, or a path that is not there.
    private fun isPermanent(e: Exception): Boolean =
        RcloneHealthLogic.isAccessDenied(e.message) ||
            (e is RcloneRpcException && (e.status == 404 || e.message.orEmpty().contains("not found", ignoreCase = true)))

    // A folder that vanished mid-run is empty, but only when rclone says so: fs.ErrorDirNotFound, whose text is
    // "directory not found" (fs/fs.go:36, v1.76.0) and which rc answers with HTTP 404 (fs/rc/params.go:316). Any other
    // "not found" (a backend's own wording, a transient hiccup) keeps the rows: the folder is skipped, not emptied.
    // The root is not a folder that can vanish: the remote's own path is wrong.
    internal fun isMissingFolder(e: Exception): Boolean =
        e is RcloneRpcException &&
            (e.status == 404 || e.message.orEmpty().contains(RcloneBridge.DIR_NOT_FOUND, ignoreCase = true))

    companion object {
        /** In a row, folders that failed for a reason that may pass; this many end the run. */
        const val MAX_CONSECUTIVE_RETRYABLE = 5

        private val OFFLINE_HINTS = listOf("no such host", "network is unreachable", "no route to host")
    }
}

/**
 * Which folders of a combine, union or alias remote another selected remote already indexes. The config is the text of
 * rclone.conf. A combine remote's `upstreams` are `dir=remote:path` pairs and each `dir` is a top-level folder of the
 * combine remote (backend/combine/combine.go: ListP at the root lists the upstream dirs; NewFs splits "dir=remote" and
 * refuses a "/" in dir; v1.76.0), so the whole `dir` subtree is a second copy of what `remote` lists. An alias or union
 * remote is a view of its upstreams, so when all of them are active the whole remote is a copy ("").
 */
internal object RcloneUpstreams {
    fun covered(config: String, remote: String, selected: Collection<String>): List<String> {
        val section = sections(config)[remote] ?: return emptyList()
        val others = selected.filter { it != remote }.toSet()
        fun active(target: String): Boolean = upstreamName(target)?.let { it in others } == true
        return when (section["type"]) {
            "combine" -> tokens(section["upstreams"].orEmpty()).mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) null else pair.substring(0, eq).takeIf { active(pair.substring(eq + 1)) }
            }
            "alias" -> if (active(section["remote"].orEmpty())) listOf("") else emptyList()
            "union" -> tokens(section["upstreams"].orEmpty()).let { all ->
                if (all.isNotEmpty() && all.all { active(it) }) listOf("") else emptyList()
            }
            else -> emptyList()
        }
    }

    // "remote:path" or "remote:path:ro"; a connection string (":backend:") or a "remote,opt=x:" override has no config name to match.
    private fun upstreamName(target: String): String? {
        val colon = target.indexOf(':')
        if (colon <= 0) return null
        val name = target.substring(0, colon)
        return name.takeIf { ',' !in it }
    }

    /** Space separated values, a double-quoted one may hold spaces (the form rclone's SpaceSepList reads). */
    private fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        var any = false
        for (c in text) {
            when {
                c == '"' -> { quoted = !quoted; any = true }
                c.isWhitespace() && !quoted -> {
                    if (any) out += current.toString()
                    current.clear()
                    any = false
                }
                else -> { current.append(c); any = true }
            }
        }
        if (any) out += current.toString()
        return out
    }

    private fun sections(config: String): Map<String, Map<String, String>> {
        val result = LinkedHashMap<String, MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                current = LinkedHashMap<String, String>().also { result[line.substring(1, line.length - 1)] = it }
            } else {
                val eq = line.indexOf('=')
                if (eq > 0) current?.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
            }
        }
        return result
    }
}

/** [RcloneIndexSource] over the bridge: operations/list, on the read-only allowlist. */
internal class BridgeIndexSource(private val bridge: RcloneBridge) : RcloneIndexSource {
    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        val depth = if (recursive) RcloneIndexListing.SLICE_DEPTH else 1
        val request = if (recursive) RcloneIndexListing.sliceRequest(remote, path, depth) else RcloneIndexListing.levelRequest(remote, path)
        // An rclone job, so the 120 s deadline and a cancelled run stop the listing in rclone too (RcloneBridge.jobWithin).
        val output = bridge.jobWithin(RcloneRpcPolicy.LIST, request, RcloneIndexListing.CALL_TIMEOUT_MS, RcloneIndexListing.MAX_JSON_CHARS)
        if (output.length > RcloneIndexListing.MAX_JSON_CHARS) return IndexPage(emptyList(), emptyList(), 0, output.length)
        return withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, path, depth) }
    }
}

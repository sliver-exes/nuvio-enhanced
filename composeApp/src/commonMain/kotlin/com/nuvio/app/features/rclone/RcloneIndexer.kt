package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The only remote calls the indexer makes. The real one goes through [RcloneBridge], so the allowlist applies. */
internal interface RcloneIndexSource {
    /** One folder: one level ([recursive] false) or a slice of [RcloneIndexListing.SLICE_DEPTH] levels below it. */
    suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage

    /** Everything below [path] in one call. Only asked when [supportsListR] is true. */
    suspend fun listSubtree(remote: String, path: String): IndexPage = throw UnsupportedOperationException("no subtree listing")

    /** The backend of [remote] lists recursively in one go (rclone's ListR feature). */
    suspend fun supportsListR(remote: String): Boolean = false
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
    /** Of [failedFolders]: for good (access denied, not found) and ones that may pass (timeouts, server errors). */
    val errorFolders: Int = 0,
    val timeoutFolders: Int = 0,
    /** Folders not listed because of the Exclude setting or because another remote covers them. */
    val excludedFolders: Int = 0,
    /** Files this run saw, by kind. */
    val videoFiles: Int = 0,
    val subtitleFiles: Int = 0,
    val otherFiles: Int = 0,
    /** Folders the run listed answered from a live write-through instead of the remote. */
    val freshFolders: Int = 0,
    /** Nothing was left out: no skipped, failed or oversize folder, none pending. Only then is the index complete. */
    val complete: Boolean = true,
) {
    /** One line for the log: folders by outcome and files by kind. */
    fun summary(): String =
        "${if (complete) "complete" else "INCOMPLETE"}: $folders folders listed, $errorFolders skipped (error), " +
            "$timeoutFolders skipped (timeout), $oversizeFolders skipped (too large), $excludedFolders excluded, " +
            "$skippedSubtrees left alone, $freshFolders already fresh; files $videoFiles video, $subtitleFiles subtitle, $otherFiles other"
}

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
        /** [childSubtree]: the folders of [page] go on as whole-subtree tasks. */
        class Listed(val task: CrawlTask, val page: IndexPage, val childSubtree: Boolean = false) : Outcome

        /** The folder could not be listed; the run goes on without it. [permanent] is for good (access denied), else it may pass. */
        class GaveUp(val task: CrawlTask, val error: Exception, val permanent: Boolean, val timeout: Boolean) : Outcome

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
        var errors = 0
        var timeouts = 0
        var excludedCount = 0
        var freshCount = 0
        var videos = 0
        var subtitles = 0
        var others = 0
        var rootEmpty = false
        var retryable = 0
        val coveredPaths = covered(remote)
        val wholeRemoteCovered = "" in coveredPaths
        val skip = excluded(remote) + coveredPaths
        fun isSkipped(path: String) = wholeRemoteCovered || RcloneExclude.isExcluded(path, skip)
        // A backend with ListR lists a whole subtree in one call; anything else is walked in slices.
        val listR = try {
            source.supportsListR(remote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

        fun filtered(it: IndexPage) =
            IndexPage(RcloneExclude.filterEntries(it.entries, skip), RcloneExclude.filterFolders(it.folders, skip), it.rawCount, it.oversizeChars, RcloneExclude.filterFolders(it.listed, skip))

        suspend fun listOnce(task: CrawlTask, recursive: Boolean): IndexPage = try {
            filtered(source.list(remote, task.path, recursive))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (task.path.isEmpty() || !isMissingFolder(e)) throw e
            IndexPage(emptyList(), emptyList())
        }

        suspend fun listSubtree(task: CrawlTask): IndexPage = try {
            filtered(source.listSubtree(remote, task.path))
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
            // The folders of a one-level answer go on as whole subtrees when the backend has ListR.
            var childSubtree = listR && !task.recursive
            try {
                var needLevel = true
                if (task.subtree) {
                    // The whole subtree in one call. Too big, or failed: this folder is listed one level and its
                    // sub-folders become subtrees of their own, which is how a big remote is cut into answers that fit.
                    try {
                        page = listSubtree(task)
                        needLevel = page.oversize
                        childSubtree = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (task.path.isEmpty() || isFatal(e)) return Outcome.Abort(e)
                        log.i { "subtree of '${task.path}' on $remote failed (${e.message}); listing one level instead" }
                    }
                    if (needLevel) {
                        task2 = CrawlTask(task.id, task.path, false, subtree = false)
                        childSubtree = true
                    }
                }
                if (needLevel) {
                    page = try {
                        listOnce(task2, task2.recursive)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (task.path.isEmpty() || isFatal(e)) return Outcome.Abort(e)
                        if (!task2.recursive) return gaveUp(task2, e)
                        // A slice that failed (a timeout, or one folder inside it that rclone cannot read) is tried once
                        // more one level deep, like an oversize one: the folders below it then go on as tasks of their own.
                        log.i { "slice of '${task.path}' on $remote failed (${e.message}); listing one level instead" }
                        task2 = CrawlTask(task.id, task.path, false)
                        listOnce(task2, false)
                    }
                    if (page.oversize && task2.recursive && task2 === task) {
                        // The slice is too big to read: its top folder alone, one level, may still fit.
                        task2 = CrawlTask(task.id, task.path, false)
                        page = listOnce(task2, false)
                    }
                }
            } catch (e: CancellationException) {
                return Outcome.Abort(e)
            } catch (e: Exception) {
                return if (isFatal(e)) Outcome.Abort(e) else gaveUp(task2, e)
            }
            return Outcome.Listed(task2, page, childSubtree)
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
                        // A folder a live listing has just filled in (write-through) needs no listing: its children go on.
                        if (!isSkipped(task.path) && store.folderFresh(remote, task.path, now(), now() - startedMs)) {
                            val kids = RcloneExclude.filterFolders(
                                store.childFolders(remote, task.path, 0, Int.MAX_VALUE).map { RclonePaths.join(task.path, it) },
                                skip,
                            )
                            store.commit(remote, run, task, emptyList(), kids.map { it to !listR }, emptyList(), subtree = listR)
                            freshCount++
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
                        if (outcome.permanent) errors++ else timeouts++
                        // Several in a row that may pass (timeouts, server errors) look like a dead remote, not bad folders.
                        if (!outcome.permanent && ++retryable >= MAX_CONSECUTIVE_RETRYABLE) throw outcome.error
                    }
                    is Outcome.Listed -> {
                        retryable = 0
                        val task2 = outcome.task
                        val page = outcome.page
                        if (isSkipped(task2.path)) excludedCount++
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
                        for (entry in page.entries) when (entry.kind) {
                            INDEX_KIND_VIDEO -> videos++
                            INDEX_KIND_SUBTITLE -> subtitles++
                            else -> others++
                        }
                        val commit = store.commit(remote, run, task2, page.entries, next, page.listed, subtree = outcome.childSubtree)
                        added += commit.added
                        changed += commit.changed
                        folderCount++
                        val current = store.status(remote)
                        onProgress(IndexProgress(remote, current.files, current.pendingFolders))
                    }
                }
            }
        }
        // Complete only when nothing was left out: no failed or oversize folder in this run, and none still skipped or pending.
        val complete = failed == 0 && warned == 0 && store.leftFolders(remote) == 0L
        val removed = store.finish(remote, run, now(), complete)
        val done = store.status(remote)
        onProgress(IndexProgress(remote, done.files, 0))
        return IndexRunResult(
            complete, added, changed, removed, folderCount, now() - startedMs, skipped, warned, rootEmpty, failed,
            errors, timeouts, excludedCount, videos, subtitles, others, freshCount, complete,
        )
    }

    private fun gaveUp(task: CrawlTask, e: Exception): Outcome.GaveUp =
        Outcome.GaveUp(task, e, isPermanent(e), e is RcloneTimeoutException || e.message.orEmpty().contains("timeout", ignoreCase = true))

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

    override suspend fun listSubtree(remote: String, path: String): IndexPage {
        val output = bridge.jobWithin(
            RcloneRpcPolicy.LIST, RcloneIndexListing.subtreeRequest(remote, path), RcloneIndexListing.SUBTREE_TIMEOUT_MS, RcloneIndexListing.MAX_JSON_CHARS,
        )
        if (output.length > RcloneIndexListing.MAX_JSON_CHARS) return IndexPage(emptyList(), emptyList(), 0, output.length)
        return withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, path, RcloneIndexListing.SUBTREE_DEPTH) }
    }

    private val listR = HashMap<String, Boolean>()

    /** operations/fsinfo: `Features.ListR` is true when the backend has a recursive listing (fs/features.go Enabled; fs/operations/rc.go fsinfo). */
    override suspend fun supportsListR(remote: String): Boolean {
        listR[remote]?.let { return it }
        val request = buildJsonObject { put("fs", "$remote:") }.toString()
        val reply = Json.parseToJsonElement(bridge.rpcWithin(RcloneRpcPolicy.FSINFO, request, FSINFO_TIMEOUT_MS)).jsonObject
        val has = reply["Features"]?.jsonObject?.get("ListR")?.jsonPrimitive?.booleanOrNull == true
        listR[remote] = has
        return has
    }

    private companion object {
        const val FSINFO_TIMEOUT_MS = 30_000L
    }
}

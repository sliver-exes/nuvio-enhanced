package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
)

/**
 * Builds or rechecks the index of one remote. One list call at a time (the caller holds the single run lock), in
 * checkpointed steps: a killed or cancelled run continues with the folders that were still queued. Below the root
 * the tree is cut into slices of a few levels, one call each, so no answer ever holds more than a slice. A listing
 * that comes back too wide ([RcloneIndexListing.WIDE_PAGE]) sends its folders down one level at a time instead,
 * and they go back to slices as soon as a listing is narrow again. The rclone transactions-per-second limit
 * applies to every call here, as everywhere else.
 */
internal class RcloneIndexer(
    private val store: RcloneIndexStore,
    private val source: RcloneIndexSource,
    private val now: () -> Long,
) {
    private val log = Logger.withTag("RcloneIndex")

    /** Folders to leave out, per remote (the Exclude setting). Not listed, and their rows are not stamped, so a run drops them. */
    var excluded: (String) -> Collection<String> = { emptyList() }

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
        var rootEmpty = false
        val skip = excluded(remote)
        while (true) {
            currentCoroutineContext().ensureActive()
            val task = store.nextTask(remote, run) ?: break
            // A recheck leaves a subtree alone when no folder in it is due; "Index now" (full) lists everything.
            if (!full && !store.subtreeDue(remote, task.path, startedMs)) {
                store.skip(remote, run, task, task.path)
                skipped++
                continue
            }
            suspend fun listOnce(recursive: Boolean): IndexPage = try {
                source.list(remote, task.path, recursive).let {
                    IndexPage(RcloneExclude.filterEntries(it.entries, skip), RcloneExclude.filterFolders(it.folders, skip), it.rawCount, it.oversizeChars)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (task.path.isEmpty() || !isMissingFolder(e)) throw e
                IndexPage(emptyList(), emptyList())
            }
            var task2 = task
            var page = if (RcloneExclude.isExcluded(task.path, skip)) IndexPage(emptyList(), emptyList()) else try {
                listOnce(task.recursive)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A slice that timed out (RcloneBridge.rpcWithin throws RcloneTimeoutException at the deadline) or
                // could not reach the server is tried once more one level deep, like an oversize one. Not the root.
                if (!task.recursive || task.path.isEmpty() || !isUnreachable(e)) throw e
                log.i { "slice of '${task.path}' on $remote failed (${e.message}); listing one level instead" }
                task2 = CrawlTask(task.id, task.path, false)
                listOnce(false)
            }
            if (page.oversize && task.recursive && task2 === task) {
                // The slice is too big to read: its top folder alone, one level, may still fit.
                page = listOnce(false)
                task2 = CrawlTask(task.id, task.path, false)
            }
            if (page.oversize) {
                store.recordWarning(remote, task2.path, page.oversizeChars.toLong(), now())
                store.skip(remote, run, task2, task2.path)
                warned++
                continue
            }
            // The root is listed one level deep first. A narrow listing sends its folders on as slices, a wide one
            // as one-level walks, which keeps every later answer small.
            if (task2.path.isEmpty() && page.rawCount == 0) rootEmpty = true
            val sliceNext = page.rawCount <= RcloneIndexListing.WIDE_PAGE
            val next = page.folders.map { it to sliceNext }
            val commit = store.commit(remote, run, task2, page.entries, next)
            added += commit.added
            changed += commit.changed
            folderCount++
            val current = store.status(remote)
            onProgress(IndexProgress(remote, current.files, current.pendingFolders))
        }
        val removed = store.finish(remote, run, now())
        val done = store.status(remote)
        onProgress(IndexProgress(remote, done.files, 0))
        return IndexRunResult(true, added, changed, removed, folderCount, now() - startedMs, skipped, warned, rootEmpty)
    }

    private fun isUnreachable(e: Exception): Boolean =
        e is RcloneTimeoutException || RcloneHealthLogic.classify(e.message) == RemoteHealthKind.Unreachable

    // A folder that vanished mid-run is empty. The root is not a folder that can vanish: the remote's own path is wrong.
    private fun isMissingFolder(e: Exception): Boolean =
        e is RcloneRpcException && (e.status == 404 || e.message.orEmpty().contains("not found", ignoreCase = true))
}

/** [RcloneIndexSource] over the bridge: operations/list, on the read-only allowlist. */
internal class BridgeIndexSource(private val bridge: RcloneBridge) : RcloneIndexSource {
    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        val depth = if (recursive) RcloneIndexListing.SLICE_DEPTH else 1
        val request = if (recursive) RcloneIndexListing.sliceRequest(remote, path, depth) else RcloneIndexListing.levelRequest(remote, path)
        val output = bridge.rpcWithin(RcloneRpcPolicy.LIST, request, RcloneIndexListing.CALL_TIMEOUT_MS)
        if (output.length > RcloneIndexListing.MAX_JSON_CHARS) return IndexPage(emptyList(), emptyList(), 0, output.length)
        return withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, path, depth) }
    }
}

package com.nuvio.app.features.rclone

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
    /** Folders to leave out, per remote (the Exclude setting). Not listed, and their rows are not stamped, so a run drops them. */
    var excluded: (String) -> Collection<String> = { emptyList() }

    suspend fun run(remote: String, onProgress: (IndexProgress) -> Unit = {}): IndexRunResult {
        val startedMs = now()
        val status = store.status(remote)
        val resume = status.state == IndexRunState.Running
        val run = if (resume) status.run else store.beginRun(remote, startedMs)
        var added = 0
        var changed = 0
        var folderCount = 0
        val skip = excluded(remote)
        while (true) {
            currentCoroutineContext().ensureActive()
            val task = store.nextTask(remote, run) ?: break
            val page = if (RcloneExclude.isExcluded(task.path, skip)) IndexPage(emptyList(), emptyList()) else try {
                source.list(remote, task.path, task.recursive).let {
                    IndexPage(RcloneExclude.filterEntries(it.entries, skip), RcloneExclude.filterFolders(it.folders, skip), it.rawCount)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isMissingFolder(e)) throw e
                IndexPage(emptyList(), emptyList())
            }
            // The root is listed one level deep first. A narrow listing sends its folders on as slices, a wide one
            // as one-level walks, which keeps every later answer small.
            val sliceNext = page.rawCount <= RcloneIndexListing.WIDE_PAGE
            val next = page.folders.map { it to sliceNext }
            val commit = store.commit(remote, run, task, page.entries, next)
            added += commit.added
            changed += commit.changed
            folderCount++
            val current = store.status(remote)
            onProgress(IndexProgress(remote, current.files, current.pendingFolders))
        }
        val removed = store.finish(remote, run, now())
        val done = store.status(remote)
        onProgress(IndexProgress(remote, done.files, 0))
        return IndexRunResult(true, added, changed, removed, folderCount, now() - startedMs)
    }

    private fun isMissingFolder(e: Exception): Boolean =
        e is RcloneRpcException && (e.status == 404 || e.message.orEmpty().contains("not found", ignoreCase = true))
}

/** [RcloneIndexSource] over the bridge: operations/list, on the read-only allowlist. */
internal class BridgeIndexSource(private val bridge: RcloneBridge) : RcloneIndexSource {
    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        val depth = if (recursive) RcloneIndexListing.SLICE_DEPTH else 1
        val request = if (recursive) RcloneIndexListing.sliceRequest(remote, path, depth) else RcloneIndexListing.levelRequest(remote, path)
        val output = bridge.rpcWithin(RcloneRpcPolicy.LIST, request, RcloneIndexListing.CALL_TIMEOUT_MS)
        return withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, path, depth) }
    }
}

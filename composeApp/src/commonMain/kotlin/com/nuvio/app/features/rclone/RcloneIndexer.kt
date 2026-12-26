package com.nuvio.app.features.rclone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The only remote calls the indexer makes. The real one goes through [RcloneBridge], so the allowlist applies. */
internal interface RcloneIndexSource {
    suspend fun supportsListR(remote: String): Boolean

    /** One folder: one level ([recursive] false) or everything below it in one list call. */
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
 * checkpointed steps: a killed or cancelled run continues with the folders that were still queued. Where the
 * backend lists recursively (ListR) each top-level folder is one call, otherwise the walk is breadth-first, one
 * folder per call. The rclone transactions-per-second limit applies to every call here, as everywhere else.
 */
internal class RcloneIndexer(
    private val store: RcloneIndexStore,
    private val source: RcloneIndexSource,
    private val now: () -> Long,
) {
    suspend fun run(remote: String, onProgress: (IndexProgress) -> Unit = {}): IndexRunResult {
        val startedMs = now()
        val status = store.status(remote)
        val resume = status.state == IndexRunState.Running
        val run = if (resume) status.run else store.beginRun(remote, startedMs)
        // Decided once per run and not stored: a resumed run reads it again (one fsinfo call), the queue keeps
        // each folder's own mode.
        val listR = runCatching { source.supportsListR(remote) }.getOrDefault(false)
        var added = 0
        var changed = 0
        var folderCount = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val task = store.nextTask(remote, run) ?: break
            val page = try {
                source.list(remote, task.path, task.recursive)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isMissingFolder(e)) throw e
                IndexPage(emptyList(), emptyList())
            }
            // The root is always listed one level deep: its files, then every top-level folder as one tree call.
            val next = page.folders.map { it to (listR && !task.recursive) }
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

/** [RcloneIndexSource] over the bridge: operations/fsinfo and operations/list, both on the read-only allowlist. */
internal class BridgeIndexSource(private val bridge: RcloneBridge) : RcloneIndexSource {
    override suspend fun supportsListR(remote: String): Boolean =
        RcloneIndexListing.supportsListR(bridge.rpc(RcloneRpcPolicy.FSINFO, RcloneIndexListing.fsInfoRequest(remote)))

    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        val request = if (recursive) RcloneIndexListing.treeRequest(remote, path) else RcloneIndexListing.levelRequest(remote, path)
        val output = bridge.rpc(RcloneRpcPolicy.LIST, request)
        return withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, path) }
    }
}

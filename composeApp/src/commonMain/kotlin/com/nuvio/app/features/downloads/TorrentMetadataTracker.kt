package com.nuvio.app.features.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Looks up the metadata of queued torrent downloads a few at a time, ahead of their turn, so the
 * queue can start whichever items are ready and leave the rest queued with their metadata waiting.
 * Everything runs on [scope]'s dispatcher; the callbacks fire there too.
 */
internal class TorrentMetadataTracker(
    private val scope: CoroutineScope,
    private val resolve: suspend (DownloadItem) -> Unit,
    private val discard: (DownloadItem) -> Unit,
    private val onResolved: () -> Unit,
    private val onFailed: (DownloadItem, String) -> Unit,
    parallelism: Int = MAX_PARALLEL_LOOKUPS,
) {
    private val permits = Semaphore(parallelism)
    private val jobs = mutableMapOf<String, Job>()
    private val ready = mutableMapOf<String, DownloadItem>()
    private val _pending = MutableStateFlow<Set<String>>(emptySet())

    /** Ids whose metadata is being fetched or waits for a lookup slot. */
    val pending: StateFlow<Set<String>> = _pending.asStateFlow()

    /** Whether [item] can start now: not a torrent, or its metadata has been fetched. */
    fun isReady(item: DownloadItem): Boolean = !item.isTorrentDownload() || item.id in ready

    /** Starts a lookup for every torrent in [items] that has none yet, oldest first. */
    fun request(items: List<DownloadItem>) {
        for (item in items) {
            if (!item.isTorrentDownload() || item.id in ready || item.id in jobs) continue
            _pending.update { it + item.id }
            jobs[item.id] = scope.launch { lookup(item) }
        }
    }

    private suspend fun lookup(item: DownloadItem) {
        val failure = try {
            permits.withPermit { resolve(item) }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            error.message?.takeIf { it.isNotBlank() } ?: "Could not get the torrent's metadata."
        }
        jobs.remove(item.id)
        _pending.update { it - item.id }
        if (failure == null) {
            ready[item.id] = item
            onResolved()
        } else {
            onFailed(item, failure)
        }
    }

    /** The item starts now: its metadata goes to the transfer, which releases it with the torrent. */
    fun consume(id: String) {
        ready.remove(id)
    }

    /** The item will not start (paused, deleted, replaced): stop its lookup and drop its metadata. */
    fun forget(id: String) {
        jobs.remove(id)?.cancel()
        _pending.update { it - id }
        ready.remove(id)?.let(discard)
    }

    fun clear() {
        (jobs.keys + ready.keys).toList().forEach(::forget)
    }

    companion object {
        const val MAX_PARALLEL_LOOKUPS = 4
    }
}

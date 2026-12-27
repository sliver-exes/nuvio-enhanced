package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class RcloneIndexState(
    /** Per remote: what the index holds and when it last finished. */
    val status: Map<String, IndexStatus> = emptyMap(),
    /** The remote being indexed right now, with the files counted so far. */
    val running: String? = null,
    val runningFiles: Long = 0,
    /** The remotes waiting for their turn, first in line first. */
    val queued: List<String> = emptyList(),
    /** The line is held because "index on Wi-Fi only" is set and the connection is not Wi-Fi. */
    val waitingForWifi: Boolean = false,
    val error: String? = null,
    /** Per remote: folders skipped for being too large to read, for Remote health. */
    val warnings: Map<String, List<IndexWarning>> = emptyMap(),
) {
    val busy: Boolean get() = running != null || queued.isNotEmpty()
}

/** How a background chunk ended: all done, more to do later, held by the device state, or failed. */
internal enum class ChunkOutcome { Done, More, Paused, Failed }

/** What a remote that was never indexed reports. */
private val emptyStatus = IndexStatus(IndexRunState.None, 0, 0, 0, 0)

/**
 * The local index of the selected remotes: build, recheck and search. Everything that talks to rclone goes
 * through [RcloneLibrary.indexSource], so the read-only allowlist and the tpslimit apply. One run at a time, in the order of [IndexQueue].
 */
internal object RcloneIndexing {
    private val log = Logger.withTag("RcloneIndex")
    private var scope = newScope()
    // One thread for the whole index run (listing, parsing, database writes): see IndexLane.
    private fun newScope() = CoroutineScope(SupervisorJob() + IndexLane.dispatcher)

    private val storeLock = Mutex()
    private var store: RcloneIndexStore? = null
    private val _state = MutableStateFlow(RcloneIndexState())
    val state: StateFlow<RcloneIndexState> = _state.asStateFlow()

    // Test seams (the simulation has no SQLite host build and no running app): the store, the source, the active remotes.
    internal var storeProvider: (suspend () -> RcloneIndexStore?)? = null
    internal var sourceProvider: suspend () -> RcloneIndexSource? = { RcloneLibrary.indexSource() }
    internal var activeRemotes: () -> List<String> = { RcloneLibrary.activeRemotes.value }
    internal var afterRun: () -> Unit = { RcloneRecent.onIndexRun() }

    /** Books the 24-hour background wake-up of a remote (idempotent); a seam for tests. */
    internal var bookDaily: (String) -> Unit = { RcloneIndexBackground.schedule(it) }

    private suspend fun openStore(): RcloneIndexStore? = storeProvider?.invoke() ?: storeLock.withLock {
        store ?: withContext(Dispatchers.Default) {
            RcloneFiles.directory()?.let { RcloneIndexDb("$it/$INDEX_FILE") }
        }?.also { store = it }
    }

    /** Reads the index status of [remotes] into [state]. */
    suspend fun refresh(remotes: Collection<String>) {
        val db = openStore() ?: return
        val (status, warnings) = withContext(Dispatchers.Default) {
            remotes.associateWith { db.status(it) } to remotes.associateWith { db.warnings(it) }.filterValues { it.isNotEmpty() }
        }
        // Merged: a refresh for some remotes must not wipe what is known about the others.
        _state.update { it.copy(status = it.status + status, warnings = it.warnings - remotes.toSet() + warnings) }
    }

    /** True when the remote has no index yet. */
    fun isUnindexed(remote: String): Boolean = (_state.value.status[remote] ?: emptyStatus).state == IndexRunState.None

    // ---- the queue --------------------------------------------------------------------------------------------
    //
    // The order lives in [queue] (pure, see IndexQueue); a single pump takes the head, runs it as its own job and
    // goes on. One job at a time keeps the process-wide tpslimit, and cancelling that one job is how a remote that
    // is switched off, a Stop, or an "Index now" of another remote ends a run: the checkpoint stays in the database.

    private val queue = MutableStateFlow(IndexQueue())
    private var pumpLock = Mutex()
    private var runJob: Job? = null
    private val failedRemotes = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Remotes whose last run failed, kept in a small file: a failed run stays unfinished in the database, so it would
     * be resumed first on every start. At the next start the healthy remotes go first and these follow.
     */
    private val failedAtLastRun: Set<String> by lazy { persistedFailed.toSet() }
    private val persistedFailed: MutableSet<String> by lazy {
        RcloneFiles.read(FAILED_FILE)?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toMutableSet() ?: mutableSetOf()
    }

    private fun markFailed(remote: String, failed: Boolean) {
        // Read the file's content before the first change (failedAtLastRun is what it held at this start).
        failedAtLastRun
        failedRemotes.update { if (failed) it + remote else it - remote }
        val changed = if (failed) persistedFailed.add(remote) else persistedFailed.remove(remote)
        if (!changed) return
        if (persistedFailed.isEmpty()) RcloneFiles.delete(FAILED_FILE) else RcloneFiles.write(FAILED_FILE, persistedFailed.joinToString("\n"))
    }

    /** Failed background chunks per remote (see [IndexChunkRetryCap]), kept in a small file so a new process knows them. */
    private var chunkFailures: Map<String, IndexChunkRetryCap.Entry>? = null

    private fun failures(): Map<String, IndexChunkRetryCap.Entry> =
        chunkFailures ?: IndexChunkRetryCap.parse(runCatching { RcloneFiles.read(CHUNK_FAILS_FILE) }.getOrNull()).also { chunkFailures = it }

    private fun saveFailures(next: Map<String, IndexChunkRetryCap.Entry>) {
        chunkFailures = next
        runCatching {
            if (next.isEmpty()) RcloneFiles.delete(CHUNK_FAILS_FILE) else RcloneFiles.write(CHUNK_FAILS_FILE, IndexChunkRetryCap.encode(next))
        }
    }

    /** "Index now", a remote switched on: the remote is tried again by background chunks at once. */
    private fun forgetChunkFailures(remotes: Collection<String>) {
        val before = failures()
        if (remotes.none { it in before }) return
        saveFailures(IndexChunkRetryCap.clear(before, remotes))
    }

    private fun publish() {
        val q = queue.value
        _state.update { it.copy(running = q.running?.remote, queued = q.waiting.map { e -> e.remote }) }
    }

    private fun mutate(change: (IndexQueue) -> IndexQueue) {
        queue.update(change)
        publish()
    }

    private fun isActive(remote: String): Boolean = remote in activeRemotes()

    private fun ensurePump(background: Boolean = true) {
        scope.launch { pump() }
        if (background) RcloneIndexBackground.ensureRunning()
    }

    /** "Index now" for several remotes: they join the end of the line. For one remote see [indexNow]. */
    fun start(remotes: Collection<String>) {
        val list = remotes.filter(::isActive).distinct()
        if (list.isEmpty()) return
        if (list.size == 1) {
            indexNow(list.single())
            return
        }
        _state.update { it.copy(error = null) }
        failedRemotes.update { it - list.toSet() }
        forgetChunkFailures(list)
        mutate { q -> list.fold(q) { acc, r -> acc.enqueue(r, IndexMode.Full) } }
        ensurePump()
    }

    /**
     * "Index now" on one remote: it goes to the front. A run of another remote is paused at its checkpoint and
     * waits right behind it ([IndexQueue.prioritize]).
     */
    fun indexNow(remote: String) {
        if (!isActive(remote)) return
        _state.update { it.copy(error = null) }
        failedRemotes.update { it - remote }
        forgetChunkFailures(listOf(remote))
        val victim = runJob
        var cancel = false
        queue.update { q ->
            val p = q.prioritize(remote)
            cancel = p.cancelRunning
            p.queue
        }
        publish()
        if (cancel) victim?.cancel()
        ensurePump()
    }

    /** A remote that was just switched on joins the line by itself: a full index when it has none, else a recheck. */
    fun switchedOn(remote: String) {
        if (!isActive(remote)) return
        scope.launch {
            val mode = modeForSwitchedOn(unindexed = isUnindexed(remote))
            failedRemotes.update { it - remote }
            forgetChunkFailures(listOf(remote))
            mutate { it.enqueue(remote, mode) }
            ensurePump()
        }
    }

    /** A remote that was switched off: its run is cancelled (checkpoint kept) and it leaves the line. */
    fun switchedOff(remote: String) {
        val victim = runJob
        var wasRunning = false
        queue.update { q ->
            wasRunning = q.running?.remote == remote
            q.remove(remote)
        }
        publish()
        if (wasRunning) victim?.cancel()
    }

    /** Stop on one remote's row: its run is cancelled (checkpoint kept) and it leaves the line; the remote stays on. */
    fun stopRemote(remote: String) = switchedOff(remote)

    /** Stop: the current run is cancelled (checkpoint kept, so it resumes from there) and the line is cleared. */
    fun stopAll() {
        val victim = runJob
        mutate { it.clear() }
        victim?.cancel()
        RcloneIndexBackground.stopRunning()
    }

    /**
     * Ends the run and clears the line without touching the background work (unlike [stopAll], which cancels the
     * unique WorkManager job: a chunk that calls it from inside its own worker would cancel itself). The checkpoint
     * stays in the database, so the next chunk resumes.
     */
    internal fun pauseQuiet() {
        val victim = runJob
        mutate { it.clear() }
        victim?.cancel()
    }

    private suspend fun awaitNetwork() {
        while (queue.value.waiting.isNotEmpty() && RcloneIndexSettingsStore.current().wifiOnly && !DownloadNetworkGuard.isOnWifi()) {
            _state.update { it.copy(waitingForWifi = true) }
            delay(NETWORK_POLL_MS)
        }
        if (_state.value.waitingForWifi) _state.update { it.copy(waitingForWifi = false) }
    }

    private suspend fun pump() {
        // This pump's own lock: wipe() gives the next scope a fresh one, so a pump of the old scope cannot block or release it.
        val lock = pumpLock
        if (!lock.tryLock()) return
        try {
            while (true) {
                awaitNetwork()
                var taken: QueueEntry? = null
                queue.update { q ->
                    val (entry, next) = q.takeNext()
                    taken = entry
                    next
                }
                publish()
                val entry = taken ?: break
                // Lazy, so Stop/switch-off can never find the previous job in runJob between launch and assignment.
                val job = scope.launch(start = CoroutineStart.LAZY) { execute(entry) }
                runJob = job
                job.start()
                try {
                    job.join()
                } finally {
                    if (!job.isCompleted) job.cancel()
                    mutate { it.finish(entry.remote) }
                }
            }
        } finally {
            lock.unlock()
        }
        // Something may have been queued between the last look and the unlock.
        if (queue.value.waiting.isNotEmpty() && queue.value.running == null) scope.launch { pump() }
    }

    /**
     * Runs one remote. Everything that is not a plain completion (switched off, Stop, preempted) arrives as a
     * cancellation; the status is read again in every case so the row shows what the checkpoint holds.
     */
    private suspend fun execute(entry: QueueEntry) {
        val remote = entry.remote
        // Cancelled between being taken and starting (switched off, Stop): nothing to do.
        if (queue.value.running?.remote != remote) return
        val db = openStore()
        val source = sourceProvider()
        if (db == null || source == null) {
            markFailed(remote, true)
            _state.update { it.copy(error = "rclone is not ready") }
            return
        }
        val indexer = RcloneIndexer(db, source) { LibraryClock.nowEpochMs() }
        indexer.excluded = RcloneBrowsePrefs::excluded
        val full = entry.mode == IndexMode.Full
        try {
            _state.update { it.copy(runningFiles = it.status[remote]?.files ?: 0) }
            if (!full && !RcloneIndexPolicy.isDue(withContext(Dispatchers.Default) { db.status(remote) }, LibraryClock.nowEpochMs())) return
            RcloneHealth.clear(remote)
            try {
                val result = indexer.run(remote, full) { progress ->
                    RcloneHealth.confirmOk(remote)
                    _state.update { s -> if (s.running == remote) s.copy(runningFiles = progress.files) else s }
                }
                log.i { "indexed $remote (${if (full) "full" else "recheck"}): +${result.added} ~${result.changed} -${result.removed} ${result.summary()} in ${result.durationMs} ms" }
                RcloneIndexBackground.schedule(remote)
                if (withContext(Dispatchers.Default) { db.status(remote).files } == 0L && result.rootEmpty) {
                    RcloneHealth.recordFailure(remote, IllegalStateException(RcloneHealthLogic.EMPTY_INDEX))
                } else {
                    RcloneHealth.recordOk(remote)
                }
                markFailed(remote, false)
                afterRun()
            } catch (e: CancellationException) {
                log.i { "index of $remote paused at its checkpoint" }
                throw e
            } catch (e: Exception) {
                markFailed(remote, true)
                log.w { "index of $remote stopped: ${e.message?.take(200)}" }
                RcloneHealth.recordFailure(remote, e)
                _state.update { it.copy(error = e.message?.take(200) ?: "unknown error") }
            }
        } finally {
            withContext(NonCancellable) {
                val (status, warned) = withContext(Dispatchers.Default) { db.status(remote) to db.warnings(remote) }
                _state.update { it.copy(status = it.status + (remote to status), warnings = it.warnings - remote + (if (warned.isEmpty()) emptyMap() else mapOf(remote to warned))) }
            }
        }
    }

    /**
     * The 24-hour recheck, and the catch-up when the app or a background worker starts: queues the active remotes
     * that have no index yet (a full run) or whose index is due or unfinished (a recheck), then waits until none of
     * them is running or waiting. Returns true when nothing is left to do, false when one of them failed, so a
     * background worker can ask to be retried. A Stop or a remote switched off ends the wait with true: that was
     * asked for. A recheck lists only what is due; "Index now" ([indexNow]) lists all.
     */
    suspend fun recheckDue(remotes: Collection<String>): Boolean {
        val names = planAndQueue(remotes, background = true) ?: return false
        if (names.isEmpty()) return true
        state.first { s -> names.none { it == s.running || it in s.queued } }
        return names.none { it in failedRemotes.value }
    }

    /** Queues what [remotes] need (see [recheckDue]); the names queued, empty when nothing is due, null when the store is not open. */
    private suspend fun planAndQueue(remotes: Collection<String>, background: Boolean): Set<String>? {
        val db = openStore() ?: return null
        val now = LibraryClock.nowEpochMs()
        val wanted = remotes.filter(::isActive)
        // An ON remote always has its daily wake-up, even before its first successful run: a remote that hit the
        // retry cap (or never finished once) is then tried again in the background.
        wanted.forEach(bookDaily)
        val plan = withContext(Dispatchers.Default) {
            wanted.mapNotNull { remote ->
                val status = db.status(remote)
                when {
                    status.state == IndexRunState.None -> QueueEntry(remote, IndexMode.Full)
                    RcloneIndexPolicy.isDue(status, now) -> QueueEntry(remote, IndexMode.Due)
                    else -> null
                }
            }
        }
        if (plan.isEmpty()) return emptySet()
        val names = plan.map { it.remote }.toSet()
        // Healthy remotes first; the ones whose last run failed (before this start) follow.
        failedRemotes.update { it - names }
        val ordered = plan.sortedBy { it.remote in failedAtLastRun }
        mutate { q -> ordered.fold(q) { acc, e -> acc.enqueue(e.remote, e.mode) } }
        ensurePump(background)
        return names
    }

    /**
     * One background chunk: the work [recheckDue] would do, but for at most [budgetMs], and only while the device
     * allows it ([RcloneIndexGate]). A run this call started is paused at its checkpoint when the budget ends or the
     * device turns busy (a run the app itself is already making in the foreground is left alone). The next chunk
     * continues from the checkpoint.
     */
    suspend fun runChunk(remotes: Collection<String>, budgetMs: Long): ChunkOutcome {
        remotes.filter(::isActive).forEach(bookDaily)
        RcloneIndexGate.pauseReason()?.let { return ChunkOutcome.Paused }
        val owned = !_state.value.busy
        // A remote whose last chunks failed three times is left alone until the daily recheck (or Index now).
        val nowMs = LibraryClock.nowEpochMs()
        val tried = remotes.filterNot { IndexChunkRetryCap.capped(failures(), it, nowMs) }
        if (tried.isEmpty()) return ChunkOutcome.Done
        val names = planAndQueue(tried, background = false) ?: return ChunkOutcome.Failed
        if (names.isEmpty()) return ChunkOutcome.Done
        val stop = CompletableDeferred<IndexPause>()
        val watcher = scope.launch {
            while (true) {
                delay(chunkWatchMs)
                val reason = RcloneIndexGate.pauseReason()
                if (reason != null) {
                    stop.complete(reason)
                    return@launch
                }
            }
        }
        val waiter = scope.async {
            state.first { s -> names.none { it == s.running || it in s.queued } }
            true
        }
        try {
            val result: Any? = withTimeoutOrNull(budgetMs) {
                select<Any> {
                    waiter.onAwait { it }
                    stop.onAwait { it }
                }
            }
            return when (result) {
                true -> {
                    val failed = names.filter { it in failedRemotes.value }
                    forgetChunkFailures(names - failed.toSet())
                    if (failed.isEmpty()) {
                        ChunkOutcome.Done
                    } else {
                        val next = IndexChunkRetryCap.recordFailure(failures(), failed, nowMs)
                        saveFailures(next)
                        // Retry only while a failing remote is under the cap; at the cap the chunk ends quietly.
                        if (failed.all { IndexChunkRetryCap.capped(next, it, nowMs) }) ChunkOutcome.Done else ChunkOutcome.Failed
                    }
                }
                is IndexPause -> {
                    if (owned) pauseQuiet()
                    ChunkOutcome.Paused
                }
                else -> {
                    if (owned) pauseQuiet()
                    ChunkOutcome.More
                }
            }
        } finally {
            watcher.cancel()
            waiter.cancel()
        }
    }

    /**
     * [filter] chips narrow the answer. The index returns its best [FILTER_FETCH] matches for the words and the chips
     * keep the ones that fit, so a chip never costs a second query. Excluded folders never show up.
     */
    suspend fun search(
        query: String,
        remotes: Collection<String>,
        limit: Int = SEARCH_LIMIT,
        filter: IndexFilter = IndexFilter(),
    ): List<IndexHit> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) {
            val prefs = RcloneBrowsePrefs.state.value
            val plain = filter.isEmpty && prefs.exclude.isEmpty()
            // With several remotes a duplicate can take a slot, so twice the wanted rows are read.
            val fetch = if (!plain) maxOf(limit, FILTER_FETCH) else if (remotes.size < 2) limit else limit * 2
            val kept = db.search(query, remotes, fetch)
                .filter { filter.matches(it) && !RcloneExclude.isExcluded(it.path, prefs.excluded(it.remote)) }
            // The same file under a combine remote and under its upstream shows once (first active remote's path).
            RcloneIndexDedupe.byNameAndSize(kept, remotes.toList()).take(limit)
        }
    }

    /**
     * [search] inside [folder] of [remotes] ("" = whole remote) and its sub-folders: the same exclusions, chips and
     * duplicate rule. Index only; the live fallback is [RcloneCloudSearch].
     */
    suspend fun searchUnder(
        query: String,
        remotes: Collection<String>,
        folder: String,
        limit: Int = SEARCH_LIMIT,
        filter: IndexFilter = IndexFilter(),
    ): List<IndexHit> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) {
            val prefs = RcloneBrowsePrefs.state.value
            val fetch = maxOf(limit, if (filter.isEmpty && prefs.exclude.isEmpty()) limit * 2 else FILTER_FETCH)
            val kept = db.searchUnder(query, remotes, folder, fetch)
                .filter { filter.matches(it) && !RcloneExclude.isExcluded(it.path, prefs.excluded(it.remote)) }
            RcloneIndexDedupe.acrossRemotes(kept, remotes.toList()).take(limit)
        }
    }

    suspend fun recentVideos(remote: String, offset: Int, limit: Int): List<IndexHit> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.recentVideos(remote, offset, limit) }
    }

    /** The files the last productive index run added to [remotes], newest first. See [RcloneIndexStore.recentlyAdded]. */
    suspend fun recentlyAdded(remotes: Collection<String>, limit: Int): List<IndexHit> {
        if (remotes.isEmpty()) return emptyList()
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.recentlyAdded(remotes, limit) }
    }

    suspend fun children(remote: String, folder: String, limit: Int = 3000): IndexChildren {
        val db = openStore() ?: return IndexChildren(emptyList(), emptyList())
        return withContext(Dispatchers.Default) { db.children(remote, folder, limit) }
    }

    suspend fun childVideos(remote: String, folder: String, offset: Int, limit: Int, archives: Boolean = false): List<IndexHit> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.childVideos(remote, folder, offset, limit, archives) }
    }

    suspend fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.childFolders(remote, folder, offset, limit) }
    }

    /** True when [folder] of [remote] was listed OK by a run or a live listing, so the index holds all of it. */
    suspend fun folderListed(remote: String, folder: String): Boolean {
        val db = openStore() ?: return false
        return withContext(Dispatchers.Default) { db.folderListed(remote, folder) }
    }

    /** Write-through of a live listing into the index. Never throws: browsing must not fail because of it. */
    suspend fun recordLive(remote: String, folder: String, entries: List<IndexEntry>, subfolders: List<String>) {
        val db = openStore() ?: return
        withContext(Dispatchers.Default) {
            try {
                db.recordLive(remote, folder, entries, subfolders, LibraryClock.nowEpochMs())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w { "could not record the live listing of $remote:$folder: ${e.message?.take(200)}" }
            }
        }
    }

    suspend fun video(remote: String, path: String): IndexHit? {
        val db = openStore() ?: return null
        return withContext(Dispatchers.Default) { db.video(remote, path) }
    }

    /** Stores the id of the title a file was matched to, if the remote has an index. See [RcloneIndexStore.setMatch]. */
    suspend fun setMatch(remote: String, path: String, normTitle: String, year: Int?, matchId: String, replace: Boolean) {
        val db = openStore() ?: return
        withContext(Dispatchers.Default) {
            try {
                db.setMatch(remote, path, normTitle, year, matchId, replace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w { "could not store a match id: ${e.message?.take(120)}" }
            }
        }
    }

    /** Candidate files for a title page: (found by matched id, found by title). Indexed lookups only. */
    suspend fun candidatesFor(
        titleKeys: Collection<String>,
        matchId: String?,
        remotes: Collection<String>,
        limit: Int,
    ): Pair<List<IndexHit>, List<IndexHit>> {
        val db = openStore() ?: return emptyList<IndexHit>() to emptyList()
        return withContext(Dispatchers.Default) {
            val byId = if (matchId != null) db.candidates(emptyList(), matchId, remotes, limit) else emptyList()
            byId to db.candidates(titleKeys, null, remotes, limit)
        }
    }

    suspend fun subtitleNames(remote: String, folder: String, namePrefix: String): List<String> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.subtitleNames(remote, folder, namePrefix) }
    }

    /** Size of the index file, for the Storage & cache screen. */
    suspend fun sizeBytes(): Long {
        val db = openStore() ?: return 0L
        return withContext(Dispatchers.Default) { db.sizeBytes() }
    }

    /** Video files per indexed remote, for the Storage & cache screen. */
    suspend fun remoteFileCounts(): Map<String, Long> {
        val db = openStore() ?: return emptyMap()
        return withContext(Dispatchers.Default) { db.remotes().associateWith { db.status(it).files } }
    }

    /** Drops the index of one remote (the Storage & cache screen). Not while that remote is being indexed. */
    suspend fun clearRemote(remote: String): Boolean {
        if (_state.value.running == remote) return false
        val db = openStore() ?: return false
        val status = withContext(Dispatchers.Default) {
            db.clear(remote)
            db.status(remote)
        }
        _state.update { it.copy(status = it.status + (remote to status), queued = it.queued - remote) }
        return true
    }

    /** Remotes that already have an index, for the background schedule. */
    suspend fun indexedRemotes(): List<String> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.remotes() }
    }

    /** Drops the index of everything (the config was replaced or removed). */
    suspend fun wipe() {
        // Stop a run that is under way first: it holds the store that is about to be closed.
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        scope = newScope()
        pumpLock = Mutex()
        runJob = null
        queue.value = IndexQueue()
        failedRemotes.value = emptySet()
        chunkFailures = null
        RcloneIndexBackground.cancelAll()
        storeLock.withLock {
            val db = store
            store = null
            withContext(Dispatchers.Default) {
                db?.close()
                INDEX_FILES.forEach { RcloneFiles.delete(it) }
            }
        }
        _state.value = RcloneIndexState()
    }

    private const val NETWORK_POLL_MS = 10_000L
    /** How often a background chunk looks at the device state (a test seam). */
    internal var chunkWatchMs = 15_000L
    private const val FAILED_FILE = "index-failed.txt"
    private const val CHUNK_FAILS_FILE = "index-chunk-failures.txt"
    const val INDEX_FILE = "index.db"
    private val INDEX_FILES = listOf(INDEX_FILE, "$INDEX_FILE-wal", "$INDEX_FILE-shm", CHUNK_FAILS_FILE)
    const val SEARCH_LIMIT = 200
    const val FILTER_FETCH = 2000
}

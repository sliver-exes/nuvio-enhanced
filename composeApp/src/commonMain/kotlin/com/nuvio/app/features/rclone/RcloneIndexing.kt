package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
    val queued: Set<String> = emptySet(),
    val error: String? = null,
    /** Per remote: folders skipped for being too large to read, for Remote health. */
    val warnings: Map<String, List<IndexWarning>> = emptyMap(),
) {
    val busy: Boolean get() = running != null || queued.isNotEmpty()
}

/** What a remote that was never indexed reports. */
private val emptyStatus = IndexStatus(IndexRunState.None, 0, 0, 0, 0)

/**
 * The local index of the selected remotes: build, recheck and search. Everything that talks to rclone goes
 * through [RcloneLibrary.indexSource], so the read-only allowlist and the tpslimit apply. One run at a time.
 */
internal object RcloneIndexing {
    private val log = Logger.withTag("RcloneIndex")
    private var scope = newScope()
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val runLock = Mutex()
    private val storeLock = Mutex()
    private var store: RcloneIndexStore? = null
    private val _state = MutableStateFlow(RcloneIndexState())
    val state: StateFlow<RcloneIndexState> = _state.asStateFlow()

    private suspend fun openStore(): RcloneIndexStore? = storeLock.withLock {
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
        _state.update { it.copy(status = status, warnings = warnings) }
    }

    /** True when the remote has no index yet. */
    fun isUnindexed(remote: String): Boolean = (_state.value.status[remote] ?: emptyStatus).state == IndexRunState.None

    /** Builds or updates the index of [remotes] in the background, one after the other. */
    fun start(remotes: Collection<String>) {
        val fresh = remotes.filter { it != _state.value.running && it !in _state.value.queued }
        if (fresh.isEmpty()) return
        _state.update { it.copy(queued = it.queued + fresh, error = null) }
        scope.launch { runQueued(fresh, onlyIfDue = false, full = true) }
    }

    /**
     * The 24-hour recheck: indexes the remotes whose index is due (or unfinished). Returns true when nothing is left
     * to do, false when something failed or was cut short, so a background worker can ask to be retried. It lists only
     * what is due: folders that changed in the last 30 days daily, older ones weekly. "Index now" ([start]) lists all.
     */
    suspend fun recheckDue(remotes: Collection<String>): Boolean {
        val db = openStore() ?: return false
        val now = LibraryClock.nowEpochMs()
        val due = withContext(Dispatchers.Default) { remotes.filter { RcloneIndexPolicy.isDue(db.status(it), now) } }
        if (due.isEmpty()) return true
        _state.update { it.copy(queued = it.queued + due) }
        return runQueued(due, onlyIfDue = true, full = false)
    }

    /**
     * [onlyIfDue] is for the automatic recheck: it was decided before the run lock was free, and another run may have
     * brought the remote up to date in the meantime.
     */
    private suspend fun runQueued(remotes: List<String>, onlyIfDue: Boolean, full: Boolean): Boolean = runLock.withLock {
        val db = openStore()
        val source = RcloneLibrary.indexSource()
        if (db == null || source == null) {
            _state.update { it.copy(queued = it.queued - remotes.toSet(), error = "rclone is not ready") }
            return@withLock false
        }
        val indexer = RcloneIndexer(db, source) { LibraryClock.nowEpochMs() }
        indexer.excluded = RcloneBrowsePrefs::excluded
        var allDone = true
        try {
            for (remote in remotes) {
                _state.update { it.copy(running = remote, runningFiles = it.status[remote]?.files ?: 0, queued = it.queued - remote) }
                if (onlyIfDue && !RcloneIndexPolicy.isDue(withContext(Dispatchers.Default) { db.status(remote) }, LibraryClock.nowEpochMs())) continue
                RcloneHealth.clear(remote)
                try {
                    val result = indexer.run(remote, full) { progress ->
                        RcloneHealth.confirmOk(remote)
                        _state.update { s -> if (s.running == remote) s.copy(runningFiles = progress.files) else s }
                    }
                    log.i {
                        "indexed $remote (${if (full) "full" else "recheck"}): +${result.added} ~${result.changed} -${result.removed} " +
                            "in ${result.folders} folders, ${result.skippedSubtrees} left alone, ${result.oversizeFolders} too large, ${result.durationMs} ms"
                    }
                    RcloneIndexBackground.schedule(remote)
                    if (withContext(Dispatchers.Default) { db.status(remote).files } == 0L && result.rootEmpty) {
                        RcloneHealth.recordFailure(remote, IllegalStateException(RcloneHealthLogic.EMPTY_INDEX))
                    } else {
                        RcloneHealth.recordOk(remote)
                    }
                    RcloneRecent.onIndexRun()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    allDone = false
                    log.w { "index of $remote stopped: ${e.message?.take(200)}" }
                    RcloneHealth.recordFailure(remote, e)
                    _state.update { it.copy(error = e.message?.take(200) ?: "unknown error") }
                }
                val (status, warned) = withContext(Dispatchers.Default) { db.status(remote) to db.warnings(remote) }
                _state.update { it.copy(status = it.status + (remote to status), warnings = it.warnings - remote + (if (warned.isEmpty()) emptyMap() else mapOf(remote to warned))) }
            }
        } finally {
            _state.update { it.copy(running = null, queued = it.queued - remotes.toSet()) }
        }
        allDone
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
            val fetch = if (filter.isEmpty && prefs.exclude.isEmpty()) limit else maxOf(limit, FILTER_FETCH)
            db.search(query, remotes, fetch)
                .filter { filter.matches(it) && !RcloneExclude.isExcluded(it.path, prefs.excluded(it.remote)) }
                .take(limit)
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

    suspend fun childVideos(remote: String, folder: String, offset: Int, limit: Int): List<IndexHit> {
        val db = openStore() ?: return emptyList()
        return withContext(Dispatchers.Default) { db.childVideos(remote, folder, offset, limit) }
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

    const val INDEX_FILE = "index.db"
    private val INDEX_FILES = listOf(INDEX_FILE, "$INDEX_FILE-wal", "$INDEX_FILE-shm")
    const val SEARCH_LIMIT = 200
    const val FILTER_FETCH = 2000
}

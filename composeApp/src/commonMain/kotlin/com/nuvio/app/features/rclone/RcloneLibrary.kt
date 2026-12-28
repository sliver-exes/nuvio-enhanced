package com.nuvio.app.features.rclone

import com.nuvio.app.core.memory.PlaybackActivity
import com.nuvio.app.core.memory.PlaybackDiagnostics
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.livetv.LiveTvSecretStorage
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

/** Where a remote's local read-only server listens and how to authenticate to it. Never logged. */
internal class RcloneFileAccess(val baseUrl: String, val headers: Map<String, String>) {
    override fun toString() = "RcloneFileAccess(<hidden>)"
}

internal enum class RclonePhase { Loading, NotConnected, NeedsPassword, Starting, Ready, Unavailable, Failed }

internal enum class RcloneProblem { WrongPassword, UnusablePassword, BadConfig, UnsupportedEncryption, NoRemotes, StartFailed, KeyLost }

internal sealed interface RcloneListState {
    data object Loading : RcloneListState

    /** [ageMs] is null for a listing that was just fetched, else how old the cached copy is. */
    class Ready(val folder: RcloneFolder, val ageMs: Long?, val refreshing: Boolean = false) : RcloneListState

    /** [timedOut]: the remote did not answer in time ([RcloneLibrary.LIST_TIMEOUT_MS]); the screen offers Retry. */
    class Failed(val detail: String, val timedOut: Boolean = false) : RcloneListState
}

internal data class RcloneUiState(
    val phase: RclonePhase = RclonePhase.Loading,
    val problem: RcloneProblem? = null,
    val remotes: List<RcloneRemote> = emptyList(),
    val selected: Set<String> = emptySet(),
    /** Remotes the user hid: always off, and out of every list but the sheet's "Hidden" section. */
    val hidden: Set<String> = emptySet(),
    val tpsLimit: Double = RcloneBridge.DEFAULT_TPS_LIMIT,
    /** The limit rclone started with; a changed [tpsLimit] applies from the next start. */
    val runningTpsLimit: Double? = null,
    val rememberPassword: Boolean = false,
    /** Set when the config could not be sealed by the secret store ([RcloneNotice]); shown as a small notice. */
    val notice: RcloneNotice? = null,
    /** The size limit of the metadata and listing cache in MB; the oldest entries go first. */
    val cacheCapMb: Int = RcloneDiskCache.DEFAULT_CAP_MB,
    /** What the cache holds now, in bytes. */
    val cacheBytes: Long = 0,
    /** Whether indexed rclone files are offered as streams on title pages. */
    val showInStreams: Boolean = true,
) {
    val selectedRemotes: List<RcloneRemote> get() = remotes.filter { it.name in selected && it.supported }

    /** The usable remotes that are not hidden: what the "x of y active" counts speak of. */
    val shownSupportedCount: Int get() = remotes.count { it.supported && it.name !in hidden }
}

@Serializable
private data class RcloneStoredState(
    val selected: List<String>? = null,
    val hidden: List<String> = emptyList(),
    val tpsLimit: Double = RcloneBridge.DEFAULT_TPS_LIMIT,
    val remember: Boolean = false,
    val generation: String = "0",
    val cacheCapMb: Int = RcloneDiskCache.DEFAULT_CAP_MB,
    val showInStreams: Boolean = true,
    /** 0 for a file written by 4.0.0 (see [migratedSelection]); [SELECTION_MODEL] once 4.1 has written it. */
    val selectionModel: Int = 0,
)

/**
 * Which remotes are switched on after a config is (re)loaded: the saved choice if it still fits. A config with no saved
 * choice (a fresh import) has every remote off; the user switches on the ones to use.
 */
internal fun resolveRcloneSelection(saved: List<String>?, remotes: List<RcloneRemote>, hidden: Set<String> = emptySet()): Set<String> {
    val usable = remotes.filter { it.supported }.map { it.name }.toSet()
    return saved?.filter { it in usable && it !in hidden }?.toSet().orEmpty()
}

internal const val SELECTION_MODEL = 1

/**
 * 4.0.0 switched every remote on after the first import and saved that list (v4.0.0 RcloneLibrary.kt:81-83 resolved a
 * missing choice to RcloneRemotes.defaultSelection, and connect() wrote the result back as `selected`), so its file cannot
 * tell a remote the user chose from one that was on by default. From a 4.0.0 file every remote therefore starts off;
 * the user switches on the ones to index. A file written by 4.1 ([SELECTION_MODEL]) is kept as it is.
 */
internal fun migratedSelection(saved: List<String>?, selectionModel: Int): List<String>? =
    if (selectionModel >= SELECTION_MODEL) saved else saved?.let { emptyList() }

/** The saved hidden names that the (new) config still has: they survive a replaced config. */
internal fun resolveRcloneHidden(saved: List<String>, remotes: List<RcloneRemote>): Set<String> {
    val names = remotes.map { it.name }.toSet()
    return saved.filter { it in names }.toSet()
}

/** What hiding or unhiding [name] does: the new hidden set and the new selection (a hidden remote is always off). */
internal data class HideResult(val hidden: Set<String>, val selected: Set<String>)

internal fun applyHide(hidden: Set<String>, selected: Set<String>, name: String, hide: Boolean): HideResult =
    if (hide) HideResult(hidden + name, selected - name) else HideResult(hidden - name, selected)

/** The sheet's order: the active remotes first, then the rest, each in config order; hidden ones apart. */
internal fun orderRemotesForSheet(remotes: List<RcloneRemote>, selected: Set<String>, hidden: Set<String>): Pair<List<RcloneRemote>, List<RcloneRemote>> {
    val (hid, shown) = remotes.partition { it.name in hidden }
    val (on, off) = shown.partition { it.name in selected && it.supported }
    return (on + off) to hid
}

/**
 * The Cloud tab's rclone side: connection, which remotes are active, and playback. Everything is read-only
 * (see [RcloneRpcPolicy]). Nothing is browsed through rclone: Discover reads the local index. The one folder listing
 * left (sidecar subtitles of a file that is not indexed) runs per remote, never blocks another remote and gives up
 * after [LIST_TIMEOUT_MS]; it is cached for 15 minutes inside the capped disk cache.
 */
internal object RcloneLibrary {
    private const val STATE_FILE = "state.json"
    private const val PASSWORD_KEY = "rclone_config_password"
    const val MIN_TPS_LIMIT = 1.0
    const val MAX_TPS_LIMIT = 100.0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    // The remotes that are switched on, kept in the state file so Discover knows them before rclone has started.
    private val _activeRemotes = MutableStateFlow(readStored().selected.orEmpty())

    /** The active remotes: indexed, and offered under Type "Cloud" in Discover. */
    val activeRemotes: StateFlow<List<String>> = _activeRemotes.asStateFlow()
    private val _state = MutableStateFlow(RcloneUiState())
    val state: StateFlow<RcloneUiState> = _state.asStateFlow()

    private val connectLock = Mutex()
    private val listLocks = HashMap<String, Mutex>()
    private val listLocksGuard = SynchronizedObject()
    private val serverLock = Mutex()
    private var started = false
    private var bridge: RcloneBridge? = null
    private var stored = RcloneStoredState()
    private var cache = newCache()
    // An imported encrypted config waits here, off disk, until its password is right.
    private var pendingConfig: String? = null
    // True once rclone was started on the session-only file: its path cannot change until the process restarts.
    private var sessionBridge = false
    private val vault = RcloneConfigVault()
    private val servers = HashMap<String, RcloneServer>()
    private val idle = RcloneIdleTracker(now = { LibraryClock.nowEpochMs() })
    private var idleJob: Job? = null

    private fun listLockFor(remote: String): Mutex = synchronized(listLocksGuard) { listLocks.getOrPut(remote) { Mutex() } }

    private fun newCache() = RcloneListCache(
        store = RcloneDiskCache.store,
        now = { LibraryClock.nowEpochMs() },
        namespace = stored.generation,
    )

    /** True when an rclone.conf is stored. A file read, so it runs off the caller's thread; it does not start rclone. */
    suspend fun hasConfig(): Boolean = withContext(Dispatchers.Default) { RcloneFiles.read(RCLONE_CONFIG_FILE) != null }

    fun ensureLoaded() {
        if (started) return
        started = true
        scope.launch {
            connectLock.withLock {
                stored = readStored()
                cache = newCache()
                _state.update {
                    it.copy(
                        tpsLimit = stored.tpsLimit,
                        rememberPassword = stored.remember,
                        cacheCapMb = stored.cacheCapMb,
                        showInStreams = stored.showInStreams,
                    )
                }
                // A session-only config of an earlier run is unreadable (its passphrase was never stored): drop it.
                RcloneFiles.delete(RCLONE_SESSION_CONFIG_FILE)
                RcloneDiskCache.dropOldArt()
                RcloneDiskCache.setCapMb(stored.cacheCapMb)
                com.nuvio.app.features.storage.StorageCache.applyCaps()
                refreshCacheSize()
                val config = RcloneFiles.read(RCLONE_CONFIG_FILE)
                if (config == null) {
                    _state.update { it.copy(phase = RclonePhase.NotConnected) }
                } else {
                    connect(config, enteredPassword = null, imported = false)
                }
            }
        }
    }

    /** Takes the text of an rclone.conf, plain or base64, from the file picker or the paste box. */
    fun importConfig(text: String, password: String? = null, remember: Boolean = false) {
        scope.launch {
            connectLock.withLock {
                val config = RcloneConfigText.resolve(text)
                if (config == null) {
                    _state.update { it.copy(problem = RcloneProblem.BadConfig) }
                    return@withLock
                }
                // A new config can point the same remote names at other storage.
                RcloneIndexing.wipe()
                pendingConfig = null
                // The servers and the fsinfo answers of the running engine belong to the old config.
                val live = bridge
                val ids = serverLock.withLock { servers.values.map { it.id }.also { servers.clear() } }
                if (live != null) {
                    ids.forEach { runCatching { live.stopServer(it) } }
                    live.features.clear()
                }
                stored = stored.copy(selected = null, generation = LibraryClock.nowEpochMs().toString(), remember = remember)
                cache = newCache()
                connect(config, enteredPassword = password, imported = true)
            }
        }
    }

    /** Answers the password prompt for the config that is already stored. */
    fun submitPassword(password: String, remember: Boolean) {
        scope.launch {
            connectLock.withLock {
                val config = pendingConfig ?: RcloneFiles.read(RCLONE_CONFIG_FILE) ?: return@withLock
                stored = stored.copy(remember = remember)
                _state.update { it.copy(rememberPassword = remember) }
                connect(config, enteredPassword = password, imported = pendingConfig != null)
            }
        }
    }

    fun clearProblem() = _state.update { it.copy(problem = null) }

    fun disconnect() {
        scope.launch {
            connectLock.withLock {
                RcloneIndexing.wipe()
                RcloneHealth.forget()
                RcloneDiskCache.clear()
                pendingConfig = null
                val live = bridge
                val ids = serverLock.withLock { servers.values.map { it.id }.also { servers.clear() } }
                if (live != null) ids.forEach { runCatching { live.stopServer(it) } }
                RcloneFiles.delete(RCLONE_CONFIG_FILE)
                RcloneFiles.delete(RcloneConfigVault.KEY_FILE)
                RcloneFiles.delete(RCLONE_SESSION_CONFIG_FILE)
                RcloneFiles.delete(STATE_FILE)
                runCatching { vault.forget() }
                runCatching { LiveTvSecretStorage.write(PASSWORD_KEY, null) }
                stored = RcloneStoredState()
                _activeRemotes.value = emptyList()
                cache = newCache()
                _state.value = RcloneUiState(phase = RclonePhase.NotConnected, runningTpsLimit = _state.value.runningTpsLimit)
            }
        }
    }

    /** Hides or unhides one remote. Hiding an active one switches it off through the queue rules (run cancelled, dequeued). */
    fun setHidden(name: String, hide: Boolean) {
        val current = _state.value
        if (current.remotes.none { it.name == name }) return
        val next = applyHide(current.hidden, current.selected, name, hide)
        stored = stored.copy(hidden = next.hidden.toList())
        _state.update { it.copy(hidden = next.hidden) }
        if (next.selected != current.selected) setSelected(next.selected) else persist()
    }

    fun setSelected(names: Set<String>) {
        val current = _state.value
        val valid = names.filter { name -> current.remotes.any { it.name == name && it.supported } && name !in current.hidden }.toSet()
        val (switchedOn, switchedOff) = selectionChange(current.selected, valid)
        stored = stored.copy(selected = valid.toList())
        persist()
        _state.update { it.copy(selected = valid) }
        _activeRemotes.value = current.remotes.filter { it.name in valid }.map { it.name }
        // Off: the run is cancelled and the remote leaves the line. On: only that remote joins it.
        switchedOff.forEach { RcloneIndexing.switchedOff(it) }
        scope.launch {
            RcloneIndexing.refresh(valid)
            switchedOn.forEach { RcloneIndexing.switchedOn(it) }
        }
    }

    fun setTpsLimit(value: Double) {
        val limit = value.coerceIn(MIN_TPS_LIMIT, MAX_TPS_LIMIT)
        stored = stored.copy(tpsLimit = limit)
        persist()
        _state.update { it.copy(tpsLimit = limit) }
    }

    fun setCacheCapMb(value: Int) {
        val cap = value.coerceIn(RcloneDiskCache.MIN_CAP_MB, RcloneDiskCache.MAX_CAP_MB)
        stored = stored.copy(cacheCapMb = cap)
        persist()
        RcloneDiskCache.setCapMb(cap)
        _state.update { it.copy(cacheCapMb = cap) }
        refreshCacheSize()
    }

    /** The settings "Clear" action: listings and looked-up metadata go; the index, the config and corrections stay. */
    fun clearCache() {
        scope.launch {
            RcloneDiskCache.clear()
            // Listings written before the clear are never read again.
            stored = stored.copy(generation = LibraryClock.nowEpochMs().toString())
            persist()
            cache = newCache()
            _state.update { it.copy(cacheBytes = 0) }
        }
    }

    fun refreshCacheSize() {
        scope.launch { _state.update { it.copy(cacheBytes = RcloneDiskCache.totalBytes()) } }
    }

    fun setShowInStreams(show: Boolean) {
        stored = stored.copy(showInStreams = show)
        persist()
        _state.update { it.copy(showInStreams = show) }
    }

    /** The "Show rclone files on title pages" setting, readable before the Cloud tab ever loaded rclone. */
    fun showInStreams(): Boolean = if (started) stored.showInStreams else readStored().showInStreams

    private suspend fun fetch(remote: String, path: String, force: Boolean): RcloneListState = try {
        val cached = if (force) null else withContext(Dispatchers.Default) { cache.read(remote, path) }
        if (cached != null) {
            RcloneListState.Ready(cached.folder, cached.ageMs)
        } else {
            val live = bridge ?: error("rclone is not running")
            // One call at a time per remote, none shared between remotes. The wait for the lock counts toward the
            // deadline, and the call itself cannot outlive it (RcloneBridge.rpcWithin), so a remote that does not
            // answer holds nothing for longer than LIST_TIMEOUT_MS.
            val output = withTimeoutOrNull(LIST_TIMEOUT_MS) {
                listLockFor(remote).withLock {
                    live.rpcWithin(RcloneRpcPolicy.LIST, RcloneListing.request(remote, path, RcloneFeatures.skipModTime(live.features.of(remote))), LIST_TIMEOUT_MS)
                }
            } ?: throw RcloneTimeoutException(RcloneRpcPolicy.LIST, LIST_TIMEOUT_MS)
            val folder = withContext(Dispatchers.Default) { RcloneListing.parse(output) }
            withContext(Dispatchers.Default) { cache.write(remote, path, folder) }
            RcloneListState.Ready(folder, null)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RcloneTimeoutException) {
        RcloneListState.Failed("", timedOut = true)
    } catch (e: Exception) {
        RcloneListState.Failed(e.message?.take(300) ?: "unknown error")
    }

    /** What the player needs for [path] on [remote]: the local URL with its credentials and same-name subtitles. */
    suspend fun playback(
        remote: String,
        path: String,
        knownSubtitleNames: List<String>? = null,
        externalPlayer: Boolean = false,
    ): RclonePlayback? {
        val began = TimeSource.Monotonic.markNow()
        if (!awaitReady()) return null
        idle.holdFor(if (externalPlayer) RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS else RcloneIdleTracker.PLAYBACK_HOLD_MS)
        val live = bridge ?: return null
        val server = try {
            serverFor(live, remote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RcloneHealth.recordFailure(remote, e)
            return null
        }
        val headers = RclonePaths.basicAuthHeader(server.credentials.user, server.credentials.password)
        val parent = RclonePaths.parent(path)
        val name = RclonePaths.name(path)
        // The stream list passes the names it already read from the local index: no listing request then.
        val subtitleNames = knownSubtitleNames ?: sidecarNames(remote, parent)
        // The sidecar to start with comes first: the remembered pick of the series, then the preferred language.
        val subtitles = RcloneSubtitleChoice.arrange(name, RcloneSubtitles.matching(name, subtitleNames)).map { tag ->
            StreamSubtitle(
                url = RclonePaths.fileUrl(server.baseUrl, RclonePaths.join(parent, tag.file)),
                language = tag.language,
                name = tag.file,
                headers = headers,
            )
        }
        RcloneLog.info("playback ready in ${began.elapsedNow().inWholeMilliseconds} ms (engine, server and subtitle names)")
        return RclonePlayback(
            title = name,
            url = RclonePaths.fileUrl(server.baseUrl, path),
            headers = headers,
            subtitles = subtitles,
            videoId = RclonePaths.videoId(remote, path),
        )
    }

    /** The local read-only server of [remote] with its credentials, for sidecar files. Null when rclone is not up. */
    suspend fun fileAccess(remote: String): RcloneFileAccess? {
        if (!awaitReady()) return null
        val live = bridge ?: return null
        val server = try {
            serverFor(live, remote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return RcloneFileAccess(server.baseUrl, RclonePaths.basicAuthHeader(server.credentials.user, server.credentials.password))
    }

    /** One folder through the listing cache (the same 15-minute copy the browser uses); null on failure. */
    suspend fun listFolder(remote: String, path: String): RcloneFolder? =
        (fetch(remote, path, force = false) as? RcloneListState.Ready)?.folder

    /**
     * One folder for Discover's live view (a folder the index does not hold yet): the same listing call and cache as
     * [listFolder], but with the failure kept so the screen can offer Retry. [force] skips the 15-minute disk copy.
     * Starts rclone when it is not up; called only when the user opens such a folder.
     */
    suspend fun listLive(remote: String, path: String, force: Boolean = false): RcloneListState {
        if (!awaitReady()) return RcloneListState.Failed("rclone is not ready")
        return fetch(remote, path, force)
    }

    /**
     * The videos in [folder] of a remote that has no index yet, for "Download folder": one operations/list call, recursive
     * when [includeSubfolders] (rclone's own depth limit, the same call the indexer slices with), started by the user
     * and under the tpslimit like every call. Null when rclone is not up, the call fails or the answer is too big to read.
     */
    suspend fun listForDownload(remote: String, folder: String, includeSubfolders: Boolean): List<IndexHit>? {
        if (!awaitReady()) return null
        val live = bridge ?: return null
        return try {
            val depth = if (includeSubfolders) RcloneRpcPolicy.MAX_LIST_DEPTH else 1
            RcloneDownloadWalk.videos(remote, folder, depth, includeSubfolders, MAX_DOWNLOAD_SLICES) { base ->
                val request = RcloneIndexListing.sliceRequest(remote, base, depth)
                live.rpcWithin(RcloneRpcPolicy.LIST, request, RcloneIndexListing.CALL_TIMEOUT_MS)
                    .takeIf { it.length <= RcloneIndexListing.MAX_JSON_CHARS }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Starts rclone if the Cloud tab has not yet (Continue Watching can open a file first) and waits for it. */
    private suspend fun awaitReady(): Boolean {
        idle.touch()
        ensureLoaded()
        val settled = withTimeoutOrNull(READY_TIMEOUT_MS) {
            state.first { it.phase != RclonePhase.Loading && it.phase != RclonePhase.Starting }
        }
        return settled?.phase == RclonePhase.Ready
    }

    private suspend fun sidecarNames(remote: String, parent: String): List<String> {
        return (fetch(remote, parent, force = false) as? RcloneListState.Ready)?.folder?.subtitles.orEmpty()
    }

    private val serverLocks = HashMap<String, Mutex>()

    /**
     * The local server of [remote]. One start at a time per remote: starting one connects to the backend, and a remote
     * that does not answer must not hold up the playback or the art of another remote.
     */
    private suspend fun serverFor(live: RcloneBridge, remote: String): RcloneServer {
        val lock = synchronized(listLocksGuard) { serverLocks.getOrPut(remote) { Mutex() } }
        idle.touch()
        return withTimeoutOrNull(SERVER_TIMEOUT_MS) {
            lock.withLock {
                val known = serverLock.withLock { servers[remote] }
                if (known != null) {
                    val running = runCatching { live.rpcWithin(RcloneRpcPolicy.SERVE_LIST, "{}", SERVER_TIMEOUT_MS) }.getOrNull()
                    if (running != null && known.id in running) return@withLock known
                    serverLock.withLock { servers.remove(remote) }
                }
                val began = TimeSource.Monotonic.markNow()
                live.startServerWithin("$remote:", SERVER_TIMEOUT_MS).also { started ->
                    serverLock.withLock { servers[remote] = started }
                    RcloneLog.info("serve started in ${began.elapsedNow().inWholeMilliseconds} ms (cold start; a running server is reused)")
                }
            }
        } ?: throw RcloneTimeoutException(RcloneRpcPolicy.SERVE_START, SERVER_TIMEOUT_MS)
    }

    /**
     * Keeps the local servers up for [ms] more (they stop after 5 idle minutes). For a long read that the app cannot
     * see from here, such as a cloud download: call it again before it runs out.
     */
    fun holdEngine(ms: Long) = idle.holdFor(ms)

    private fun startIdleWatch() {
        if (idleJob?.isActive == true) return
        idleJob = scope.launch {
            while (true) {
                delay(IDLE_POLL_MS)
                if (idle.shouldTrim(busy = PlaybackActivity.isActive)) trimEngine()
            }
        }
    }

    /** Stops the servers and hands memory back; the engine itself stays loaded and starts servers again on demand. */
    private suspend fun trimEngine() {
        val live = bridge ?: return
        val before = PlaybackDiagnostics.extraSample?.let { runCatching { it() }.getOrNull() }
        val ids = serverLock.withLock { servers.values.map { it.id }.also { servers.clear() } }
        ids.forEach { runCatching { live.stopServer(it) } }
        val how = try {
            live.trimMemory()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "failed"
        }
        idle.markTrimmed()
        val after = PlaybackDiagnostics.extraSample?.let { runCatching { it() }.getOrNull() }
        RcloneLog.info("idle 5 min: stopped ${ids.size} server(s), memory trim=$how; before [${before ?: "n/a"}] after [${after ?: "n/a"}]")
    }

    /** The indexer's door to rclone, once rclone is up; null when it cannot start (for example a locked config). */
    suspend fun indexSource(): RcloneIndexSource? {
        if (!awaitReady()) return null
        return bridge?.let { SlowLaneSource(BridgeIndexSource(it, IndexLane.dispatcher), IndexLane.shared) }
    }

    /** The selected remotes once rclone is up, empty when it is not: what a background recheck works on. */
    suspend fun selectedRemotesForIndex(): List<String> {
        if (!awaitReady()) return emptyList()
        return state.value.selectedRemotes.map { it.name }
    }

    // ---- connecting -------------------------------------------------------------------------------------------

    /**
     * Must run under [connectLock]. [config] is what was imported or read from disk: plain, rclone-encrypted,
     * `openssl enc` or `NUVIOENC1:`. Whatever it is, the file that stays on disk is rclone-encrypted under a random
     * passphrase that only the secret store can unwrap ([RcloneConfigVault]); a plain or password-encrypted config is
     * opened in memory and sealed on the way in, so no plaintext copy is ever written.
     */
    private suspend fun connect(config: String, enteredPassword: String?, imported: Boolean) {
        var password: String? = null
        var plain = config
        // The config is opened with a password someone typed (or a remembered one): it still has to be sealed.
        var needsSeal = false
        val kind = RcloneConfigCrypto.kind(config)
        if (kind == RcloneConfigCrypto.Kind.UnsupportedEncryption) {
            fail(RcloneProblem.UnsupportedEncryption)
            return
        }
        var vaultOpened = false
        // The password that opens a config already on disk that is not sealed (kept when sealing is not possible).
        var diskPassword: String? = null
        var notice: RcloneNotice? = null
        var confName = RCLONE_CONFIG_FILE
        if (!imported && kind == RcloneConfigCrypto.Kind.Encrypted) {
            val keyText = RcloneFiles.read(RcloneConfigVault.KEY_FILE)
            if (keyText != null) {
                val opened = try {
                    vault.open(keyText)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A passing fault of the secret store: keep every file, report, and try again next start.
                    fail(RcloneProblem.StartFailed)
                    return
                }
                val passphrase = (opened as? RcloneConfigVault.Opened.Ok)?.passphrase
                val result = passphrase?.let { withContext(Dispatchers.Default) { RcloneConfigCrypto.decrypt(config, it) } }
                if (result?.check != RcloneConfigCrypto.PasswordCheck.Correct) {
                    // The key is gone (new device, cleared Keystore): the config cannot be read, so ask for it again.
                    RcloneFiles.delete(RCLONE_CONFIG_FILE)
                    RcloneFiles.delete(RcloneConfigVault.KEY_FILE)
                    _state.update { it.copy(phase = RclonePhase.NotConnected, problem = RcloneProblem.KeyLost) }
                    return
                }
                password = passphrase
                plain = result?.plaintext.orEmpty()
                vaultOpened = true
            }
        }
        if (!vaultOpened) {
            when (kind) {
                RcloneConfigCrypto.Kind.Plain -> needsSeal = true
                else -> {
                    needsSeal = true
                    val remembered = if (enteredPassword == null && kind == RcloneConfigCrypto.Kind.Encrypted) readRemembered() else null
                    val candidate = enteredPassword ?: remembered
                    diskPassword = candidate
                    if (candidate == null) {
                        if (imported) pendingConfig = config
                        _state.update { it.copy(phase = RclonePhase.NeedsPassword, problem = null) }
                        return
                    }
                    val opened = withContext(Dispatchers.Default) { RcloneConfigCrypto.decrypt(config, candidate) }
                    when (opened.check) {
                        RcloneConfigCrypto.PasswordCheck.Correct -> plain = opened.plaintext.orEmpty()
                        RcloneConfigCrypto.PasswordCheck.Corrupt -> {
                            fail(RcloneProblem.BadConfig)
                            return
                        }
                        else -> {
                            if (remembered != null) runCatching { LiveTvSecretStorage.write(PASSWORD_KEY, null) }
                            if (imported) pendingConfig = config
                            val problem = if (opened.check == RcloneConfigCrypto.PasswordCheck.Unusable) {
                                RcloneProblem.UnusablePassword
                            } else {
                                RcloneProblem.WrongPassword
                            }
                            _state.update { it.copy(phase = RclonePhase.NeedsPassword, problem = problem) }
                            return
                        }
                    }
                }
            }
        }
        var toWrite: String? = null
        var keyToWrite: String? = null
        if (needsSeal) {
            val remotesBefore = RcloneRemotes.parse(plain)
            if (remotesBefore.none { it.supported }) {
                fail(RcloneProblem.NoRemotes)
                return
            }
            // A secret store that cannot be written never leaves the app without a config (see [planSeal]).
            val plan = withContext(Dispatchers.Default) {
                if (sessionBridge) planSessionOnly(plain) else planSeal(vault, plain, imported, diskPassword)
            }
            when (plan) {
                is SealPlan.Seal -> {
                    password = plan.sealed.passphrase
                    toWrite = plan.sealed.confText
                    keyToWrite = plan.sealed.keyFileText
                }
                is SealPlan.KeepOnDisk -> {
                    if (sessionBridge) {
                        fail(RcloneProblem.StartFailed)
                        return
                    }
                    password = plan.password
                    notice = RcloneNotice.SealPending
                }
                is SealPlan.SessionOnly -> {
                    // rclone keeps the config path it started with: a running engine on the real file cannot move.
                    if (bridge != null && !sessionBridge) {
                        fail(RcloneProblem.StartFailed)
                        return
                    }
                    password = plan.passphrase
                    toWrite = plan.confText
                    confName = RCLONE_SESSION_CONFIG_FILE
                    notice = RcloneNotice.SessionOnly
                }
            }
        }
        pendingConfig = null
        val unlockedWith: String? = password
        val remotes = RcloneRemotes.parse(plain)
        if (remotes.none { it.supported }) {
            fail(RcloneProblem.NoRemotes)
            return
        }
        _state.update { it.copy(phase = RclonePhase.Starting, problem = null) }
        val live = bridge
        try {
            if (live != null) {
                // Already running: hand over the new password before the file changes, so that rclone never
                // tries to read an encrypted file with the old key.
                if (unlockedWith != null) live.unlockConfig(unlockedWith)
                if (toWrite != null && !saveSealed(keyToWrite, confName, toWrite)) error("could not save the config")
            } else {
                if (toWrite != null && !saveSealed(keyToWrite, confName, toWrite)) error("could not save the config")
                val directory = RcloneFiles.directory() ?: error("no storage")
                val created = RcloneBridge.createOrNull(stored.tpsLimit, onActivity = idle::touch)
                if (created == null) {
                    _state.update { it.copy(phase = RclonePhase.Unavailable) }
                    return
                }
                created.initialize("$directory/$confName", unlockedWith)
                bridge = created
                sessionBridge = confName == RCLONE_SESSION_CONFIG_FILE
                startIdleWatch()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(RcloneProblem.StartFailed)
            return
        }
        if (unlockedWith != null) {
            // The verified rc call: with the password given, rclone itself has to read the config and list the remotes.
            val names = try {
                bridge?.remoteNames().orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (remotes.filter { it.supported }.any { it.name !in names }) {
                fail(RcloneProblem.StartFailed)
                return
            }
            // The typed password is not needed again: the sealed file opens with the vault. Nothing is remembered.
            // An unsealed file on disk still opens only with it, so a remembered password stays then.
            if (notice != RcloneNotice.SealPending) runCatching { LiveTvSecretStorage.write(PASSWORD_KEY, null) }
        }
        val hidden = resolveRcloneHidden(stored.hidden, remotes)
        val selected = resolveRcloneSelection(stored.selected, remotes, hidden)
        stored = stored.copy(selected = selected.toList(), hidden = hidden.toList())
        // A session-only config writes nothing: not even the state file.
        if (notice != RcloneNotice.SessionOnly) persist()
        _activeRemotes.value = remotes.filter { it.name in selected }.map { it.name }
        _state.update {
            it.copy(
                phase = RclonePhase.Ready,
                problem = null,
                remotes = remotes,
                selected = selected,
                hidden = hidden,
                runningTpsLimit = stored.tpsLimit,
                notice = notice,
            )
        }
        refreshCacheSize()
        // A finished index older than a day (or an unfinished one) is brought up to date whenever the app opens.
        scope.launch {
            RcloneIndexing.refresh(selected)
            RcloneIndexing.recheckDue(selected)
        }
    }

    /** Key file first, then the config (replaced in one step by [RcloneFiles.write]): the old plaintext is gone with it. */
    private fun saveSealed(keyText: String?, confName: String, confText: String): Boolean =
        (keyText == null || RcloneFiles.write(RcloneConfigVault.KEY_FILE, keyText)) && RcloneFiles.write(confName, confText)

    private fun fail(problem: RcloneProblem) {
        _state.update { it.copy(phase = RclonePhase.Failed, problem = problem) }
    }

    private fun readRemembered(): String? = runCatching { LiveTvSecretStorage.read(PASSWORD_KEY) }.getOrNull()

    private fun readStored(): RcloneStoredState = (
        RcloneFiles.read(STATE_FILE)
            ?.let { runCatching { json.decodeFromString<RcloneStoredState>(it) }.getOrNull() }
            ?: RcloneStoredState()
        ).let { it.copy(selected = migratedSelection(it.selected, it.selectionModel), selectionModel = SELECTION_MODEL) }

    private fun persist() {
        RcloneFiles.write(STATE_FILE, json.encodeToString(RcloneStoredState.serializer(), stored.copy(selectionModel = SELECTION_MODEL)))
    }

    private const val READY_TIMEOUT_MS = 15_000L

    /** Most slice calls one "Download folder" listing may make (each is MAX_LIST_DEPTH levels of one folder). */
    private const val MAX_DOWNLOAD_SLICES = 200

    /** A folder listing that has not answered by now ends with an error row and a Retry. */
    const val LIST_TIMEOUT_MS = 45_000L

    private const val SERVER_TIMEOUT_MS = 40_000L
    private const val IDLE_POLL_MS = 30_000L
}

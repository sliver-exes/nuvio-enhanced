package com.nuvio.app.features.rclone

import com.nuvio.app.core.memory.PlaybackActivity
import com.nuvio.app.core.memory.PlaybackDiagnostics
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.livetv.LiveTvSecretStorage
import com.nuvio.app.features.streams.StreamSubtitle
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

internal enum class RcloneProblem { WrongPassword, UnusablePassword, BadConfig, UnsupportedEncryption, NoRemotes, StartFailed }

internal sealed interface RcloneListState {
    data object Loading : RcloneListState

    /** [ageMs] is null for a listing that was just fetched, else how old the cached copy is. */
    class Ready(val folder: RcloneFolder, val ageMs: Long?, val refreshing: Boolean = false) : RcloneListState

    class Failed(val detail: String) : RcloneListState
}

internal data class RcloneBrowserState(val path: String = "", val list: RcloneListState = RcloneListState.Loading)

internal data class RcloneUiState(
    val phase: RclonePhase = RclonePhase.Loading,
    val problem: RcloneProblem? = null,
    val remotes: List<RcloneRemote> = emptyList(),
    val selected: Set<String> = emptySet(),
    /** The remote being browsed, or null for the "All selected" view. */
    val active: String? = null,
    val browsers: Map<String, RcloneBrowserState> = emptyMap(),
    val allView: Map<String, RcloneListState> = emptyMap(),
    val tpsLimit: Double = RcloneBridge.DEFAULT_TPS_LIMIT,
    /** The limit rclone started with; a changed [tpsLimit] applies from the next start. */
    val runningTpsLimit: Double? = null,
    val rememberPassword: Boolean = false,
    /** Look up posters online for title-like names on screen. On by default; sidecar art is used either way. */
    val autoLookup: Boolean = true,
    /** Grab a frame for files that are not a known title. */
    val thumbnails: Boolean = true,
    /** Allow those frame grabs on mobile data (they read a little of each video). */
    val thumbsOnMobileData: Boolean = true,
    /** Whether indexed rclone files are offered as streams on title pages. */
    val showInStreams: Boolean = true,
) {
    val selectedRemotes: List<RcloneRemote> get() = remotes.filter { it.name in selected && it.supported }
}

@Serializable
private data class RcloneStoredState(
    val selected: List<String>? = null,
    val tpsLimit: Double = RcloneBridge.DEFAULT_TPS_LIMIT,
    val remember: Boolean = false,
    val generation: String = "0",
    val autoLookup: Boolean = true,
    val thumbnails: Boolean = true,
    val thumbsOnMobileData: Boolean = true,
    val showInStreams: Boolean = true,
)

/** Which remotes are selected after a config is (re)loaded: the saved choice if it still fits, else the default. */
internal fun resolveRcloneSelection(saved: List<String>?, remotes: List<RcloneRemote>): Set<String> {
    val usable = remotes.filter { it.supported }.map { it.name }.toSet()
    return if (saved == null) RcloneRemotes.defaultSelection(remotes) else saved.filter { it in usable }.toSet()
}

/**
 * The Cloud tab's rclone side: connection, remote selection, folder browsing and playback. Everything is read-only
 * (see [RcloneRpcPolicy]); one listing runs at a time; a folder listing is cached for 15 minutes.
 */
internal object RcloneLibrary {
    private const val STATE_FILE = "state.json"
    private const val PASSWORD_KEY = "rclone_config_password"
    const val MIN_TPS_LIMIT = 1.0
    const val MAX_TPS_LIMIT = 100.0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(RcloneUiState())
    val state: StateFlow<RcloneUiState> = _state.asStateFlow()

    private val connectLock = Mutex()
    private val listLock = Mutex()
    private val serverLock = Mutex()
    private var started = false
    private var bridge: RcloneBridge? = null
    private var stored = RcloneStoredState()
    private var cache = newCache()
    // An imported encrypted config waits here, off disk, until its password is right.
    private var pendingConfig: String? = null
    private var browseJob: Job? = null
    private var allJob: Job? = null
    private val servers = HashMap<String, RcloneServer>()
    private val idle = RcloneIdleTracker(now = { LibraryClock.nowEpochMs() })
    private var idleJob: Job? = null

    private fun newCache() = RcloneListCache(
        store = object : RcloneTextStore {
            override fun read(path: String): String? = AppFileCache.read(path)
            override fun write(path: String, text: String) = AppFileCache.write(path, text)
        },
        now = { LibraryClock.nowEpochMs() },
        namespace = stored.generation,
    )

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
                        autoLookup = stored.autoLookup,
                        thumbnails = stored.thumbnails,
                        thumbsOnMobileData = stored.thumbsOnMobileData,
                        showInStreams = stored.showInStreams,
                    )
                }
                val config = RcloneFiles.read(RCLONE_CONFIG_FILE)
                if (config == null) {
                    _state.update { it.copy(phase = RclonePhase.NotConnected) }
                } else {
                    connect(config, enteredPassword = null, imported = false)
                }
            }
        }
    }

    /** Takes the text of an rclone.conf from the file picker or the paste box. */
    fun importConfig(text: String, password: String? = null, remember: Boolean = false) {
        scope.launch {
            connectLock.withLock {
                val config = text.removePrefix("﻿")
                if (!looksLikeConfig(config)) {
                    _state.update { it.copy(problem = RcloneProblem.BadConfig) }
                    return@withLock
                }
                cancelJobs()
                // A new config can point the same remote names at other storage.
                RcloneIndexing.wipe()
                pendingConfig = null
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
                cancelJobs()
                RcloneIndexing.wipe()
                RcloneArt.wipe()
                pendingConfig = null
                val live = bridge
                val ids = serverLock.withLock { servers.values.map { it.id }.also { servers.clear() } }
                if (live != null) ids.forEach { runCatching { live.stopServer(it) } }
                RcloneFiles.delete(RCLONE_CONFIG_FILE)
                RcloneFiles.delete(STATE_FILE)
                runCatching { LiveTvSecretStorage.write(PASSWORD_KEY, null) }
                stored = RcloneStoredState()
                cache = newCache()
                _state.value = RcloneUiState(phase = RclonePhase.NotConnected, runningTpsLimit = _state.value.runningTpsLimit)
            }
        }
    }

    fun setSelected(names: Set<String>) {
        val current = _state.value
        val valid = names.filter { name -> current.remotes.any { it.name == name && it.supported } }.toSet()
        stored = stored.copy(selected = valid.toList())
        persist()
        val active = current.active?.takeIf { it in valid }
        val next = active ?: if (valid.size == 1) valid.first() else null
        _state.update { it.copy(selected = valid, active = next, allView = emptyMap()) }
        selectRemote(next, forceView = true)
        scope.launch { RcloneIndexing.refresh(valid) }
    }

    fun setTpsLimit(value: Double) {
        val limit = value.coerceIn(MIN_TPS_LIMIT, MAX_TPS_LIMIT)
        stored = stored.copy(tpsLimit = limit)
        persist()
        _state.update { it.copy(tpsLimit = limit) }
    }

    fun setArtSettings(autoLookup: Boolean, thumbnails: Boolean, thumbsOnMobileData: Boolean) {
        stored = stored.copy(autoLookup = autoLookup, thumbnails = thumbnails, thumbsOnMobileData = thumbsOnMobileData)
        persist()
        _state.update { it.copy(autoLookup = autoLookup, thumbnails = thumbnails, thumbsOnMobileData = thumbsOnMobileData) }
        RcloneArt.settingsChanged()
    }

    fun setShowInStreams(show: Boolean) {
        stored = stored.copy(showInStreams = show)
        persist()
        _state.update { it.copy(showInStreams = show) }
    }

    /** The "Show rclone files on title pages" setting, readable before the Cloud tab ever loaded rclone. */
    fun showInStreams(): Boolean = if (started) stored.showInStreams else readStored().showInStreams

    /** A chip: one remote, or null for "All selected". */
    fun selectRemote(remote: String?, forceView: Boolean = false) {
        val current = _state.value
        if (!forceView && current.active == remote && (remote != null || current.allView.isNotEmpty())) return
        _state.update { it.copy(active = remote) }
        if (remote == null) loadAll() else openPath(remote, current.browsers[remote]?.path.orEmpty(), force = false)
    }

    fun openFolder(remote: String, name: String) {
        val path = RclonePaths.join(_state.value.browsers[remote]?.path.orEmpty(), name)
        _state.update { it.copy(active = remote) }
        openPath(remote, path, force = false)
    }

    /** Opens a folder of the All view: switches to its remote with that top-level folder open. */
    fun openFromAll(remote: String, name: String) {
        _state.update { it.copy(active = remote) }
        openPath(remote, name, force = false)
    }

    fun goTo(remote: String, path: String) = openPath(remote, path, force = false)

    fun back(remote: String) {
        val path = _state.value.browsers[remote]?.path.orEmpty()
        if (path.isNotEmpty()) openPath(remote, RclonePaths.parent(path), force = false)
    }

    /** Pull to refresh: skips the cache for what is on screen. */
    fun refresh() {
        scope.launch { RcloneArt.forgetListings() }
        val current = _state.value
        val remote = current.active
        if (remote == null) loadAll(force = true) else openPath(remote, current.browsers[remote]?.path.orEmpty(), force = true)
    }

    private fun openPath(remote: String, path: String, force: Boolean) {
        browseJob?.cancel()
        allJob?.cancel()
        val previous = (_state.value.browsers[remote]?.list as? RcloneListState.Ready)
            ?.takeIf { force && _state.value.browsers[remote]?.path == path }
        _state.update {
            it.copy(
                browsers = it.browsers + (remote to RcloneBrowserState(
                    path,
                    if (previous != null) RcloneListState.Ready(previous.folder, previous.ageMs, refreshing = true) else RcloneListState.Loading,
                )),
            )
        }
        browseJob = scope.launch {
            val result = fetch(remote, path, force)
            _state.update { s ->
                if (s.browsers[remote]?.path != path) s else s.copy(browsers = s.browsers + (remote to RcloneBrowserState(path, result)))
            }
        }
    }

    private fun loadAll(force: Boolean = false) {
        browseJob?.cancel()
        allJob?.cancel()
        val remotes = _state.value.selectedRemotes.map { it.name }
        _state.update { s ->
            s.copy(allView = remotes.associateWith { name ->
                val old = s.allView[name]
                if (!force && old is RcloneListState.Ready) old else RcloneListState.Loading
            })
        }
        allJob = scope.launch {
            // One remote after the other, so the rate limit holds and the first group shows early.
            for (name in remotes) {
                if (!force && _state.value.allView[name] is RcloneListState.Ready) continue
                val result = fetch(name, "", force)
                _state.update { s -> if (name in s.allView) s.copy(allView = s.allView + (name to result)) else s }
            }
        }
    }

    private suspend fun fetch(remote: String, path: String, force: Boolean): RcloneListState = try {
        val cached = if (force) null else withContext(Dispatchers.Default) { cache.read(remote, path) }
        if (cached != null) {
            RcloneListState.Ready(cached.folder, cached.ageMs)
        } else {
            listLock.withLock {
                val live = bridge ?: error("rclone is not running")
                val output = live.rpc(RcloneRpcPolicy.LIST, RcloneListing.request(remote, path))
                val folder = withContext(Dispatchers.Default) { RcloneListing.parse(output) }
                withContext(Dispatchers.Default) { cache.write(remote, path, folder) }
                RcloneListState.Ready(folder, null)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RcloneListState.Failed(e.message?.take(300) ?: "unknown error")
    }

    private fun cancelJobs() {
        browseJob?.cancel()
        allJob?.cancel()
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
            return null
        }
        val headers = RclonePaths.basicAuthHeader(server.credentials.user, server.credentials.password)
        val parent = RclonePaths.parent(path)
        val name = RclonePaths.name(path)
        // The stream list passes the names it already read from the local index: no listing request then.
        val subtitleNames = knownSubtitleNames ?: sidecarNames(remote, parent)
        val subtitles = RcloneSubtitles.matching(name, subtitleNames).map { (file, language) ->
            StreamSubtitle(
                url = RclonePaths.fileUrl(server.baseUrl, RclonePaths.join(parent, file)),
                language = language,
                name = file,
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

    /** The local read-only server of [remote] with its credentials, for sidecar files and thumbnails. Null when rclone is not up. */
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
        val shown = _state.value.browsers[remote]
        if (shown?.path == parent) (shown.list as? RcloneListState.Ready)?.let { return it.folder.subtitles }
        return (fetch(remote, parent, force = false) as? RcloneListState.Ready)?.folder?.subtitles.orEmpty()
    }

    private suspend fun serverFor(live: RcloneBridge, remote: String): RcloneServer = serverLock.withLock {
        idle.touch()
        servers[remote]?.let { known ->
            val running = runCatching { live.rpc(RcloneRpcPolicy.SERVE_LIST) }.getOrNull()
            if (running != null && known.id in running) return@withLock known
            servers.remove(remote)
        }
        val began = TimeSource.Monotonic.markNow()
        live.startServer("$remote:").also {
            servers[remote] = it
            RcloneLog.info("serve started in ${began.elapsedNow().inWholeMilliseconds} ms (cold start; a running server is reused)")
        }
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
        return bridge?.let(::BridgeIndexSource)
    }

    /** The selected remotes once rclone is up, empty when it is not: what a background recheck works on. */
    suspend fun selectedRemotesForIndex(): List<String> {
        if (!awaitReady()) return emptyList()
        return state.value.selectedRemotes.map { it.name }
    }

    // ---- connecting -------------------------------------------------------------------------------------------

    private fun looksLikeConfig(text: String): Boolean {
        if (text.isBlank() || text.length > MAX_CONFIG_CHARS) return false
        return when (RcloneConfigCrypto.kind(text)) {
            RcloneConfigCrypto.Kind.Plain -> text.lineSequence().any { it.trim().let { l -> l.startsWith('[') && l.endsWith(']') } }
            else -> true
        }
    }

    /** Must run under [connectLock]. */
    private suspend fun connect(config: String, enteredPassword: String?, imported: Boolean) {
        var password: String? = null
        var plain = config
        when (RcloneConfigCrypto.kind(config)) {
            RcloneConfigCrypto.Kind.UnsupportedEncryption -> {
                fail(RcloneProblem.UnsupportedEncryption)
                return
            }
            RcloneConfigCrypto.Kind.Encrypted -> {
                val remembered = if (enteredPassword == null) readRemembered() else null
                val candidate = enteredPassword ?: remembered
                if (candidate == null) {
                    if (imported) pendingConfig = config
                    _state.update { it.copy(phase = RclonePhase.NeedsPassword, problem = null) }
                    return
                }
                val opened = withContext(Dispatchers.Default) { RcloneConfigCrypto.decrypt(config, candidate) }
                when (opened.check) {
                    RcloneConfigCrypto.PasswordCheck.Correct -> {
                        password = candidate
                        plain = opened.plaintext.orEmpty()
                    }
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
            RcloneConfigCrypto.Kind.Plain -> Unit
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
                if (imported && !RcloneFiles.write(RCLONE_CONFIG_FILE, config)) error("could not save the config")
            } else {
                if (imported && !RcloneFiles.write(RCLONE_CONFIG_FILE, config)) error("could not save the config")
                val directory = RcloneFiles.directory() ?: error("no storage")
                val created = RcloneBridge.createOrNull(stored.tpsLimit, onActivity = idle::touch)
                if (created == null) {
                    _state.update { it.copy(phase = RclonePhase.Unavailable) }
                    return
                }
                created.initialize("$directory/$RCLONE_CONFIG_FILE", unlockedWith)
                bridge = created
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
            runCatching { LiveTvSecretStorage.write(PASSWORD_KEY, if (stored.remember) unlockedWith else null) }
        }
        val selected = resolveRcloneSelection(stored.selected, remotes)
        if (imported || stored.selected == null) persist()
        val single = selected.singleOrNull()
        _state.update {
            it.copy(
                phase = RclonePhase.Ready,
                problem = null,
                remotes = remotes,
                selected = selected,
                active = single,
                browsers = emptyMap(),
                allView = emptyMap(),
                runningTpsLimit = stored.tpsLimit,
            )
        }
        selectRemote(single, forceView = true)
        // A finished index older than a day (or an unfinished one) is brought up to date whenever the app opens.
        scope.launch {
            RcloneIndexing.refresh(selected)
            RcloneIndexing.recheckDue(selected)
        }
    }

    private fun fail(problem: RcloneProblem) {
        _state.update { it.copy(phase = RclonePhase.Failed, problem = problem) }
    }

    private fun readRemembered(): String? = runCatching { LiveTvSecretStorage.read(PASSWORD_KEY) }.getOrNull()

    private fun readStored(): RcloneStoredState =
        RcloneFiles.read(STATE_FILE)
            ?.let { runCatching { json.decodeFromString<RcloneStoredState>(it) }.getOrNull() }
            ?: RcloneStoredState()

    private fun persist() {
        RcloneFiles.write(STATE_FILE, json.encodeToString(RcloneStoredState.serializer(), stored))
    }

    private const val MAX_CONFIG_CHARS = 2_000_000
    private const val READY_TIMEOUT_MS = 15_000L
    private const val IDLE_POLL_MS = 30_000L
}

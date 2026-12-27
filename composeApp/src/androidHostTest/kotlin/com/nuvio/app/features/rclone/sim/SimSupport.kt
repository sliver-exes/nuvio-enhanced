package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Properties
import kotlinx.coroutines.runBlocking

/*
 * The rclone simulation harness: Nuvio's real rclone code (RcloneBridge, RcloneIndexer, BridgeIndexSource, the listing
 * parsers and the pure browse, search, download and queue logic) against a real rclone v1.76.0 `rcd` with fixture
 * remotes. CI starts the rcd (.github/scripts/ci-sim.sh) and writes build/rclone-sim/env.properties; without
 * that file every sim test is skipped, so the normal Check run is not affected.
 *
 * What is real: everything that talks to rclone and parses its answers. What is not: the SQLite store (the bundled
 * SQLite driver has no host build, so [SimIndexStore] keeps the store contract in memory, as MemoryIndexStore does for
 * the unit tests) and the private browse and download flows of the RcloneDiscover, RcloneLibrary and
 * RcloneFolderDownloads singletons, which [SimApp] repeats call for call, line references in the comments.
 */

/** Where the CI script put the running rcd and the fixtures; null fields mean the simulation is not configured. */
internal object SimEnv {
    private val props: Properties? = run {
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "build/rclone-sim/env.properties") }
            .firstOrNull { it.isFile }
        file?.let { f -> Properties().also { p -> f.inputStream().use { s -> p.load(s) } } }
    }

    val configured: Boolean get() = props != null
    val url: String get() = props!!.getProperty("url")
    val dir: File get() = File(props!!.getProperty("dir"))
    val data: File get() = File(dir, "data")
    val configPath: String get() = File(dir, "rclone.conf").path
    /** Request log of the `rclone serve s3` behind sim-s3big (50,000 files in 5,050 folders, a backend with ListR); null without it. */
    val s3Log: File? get() = props?.getProperty("s3log")?.let { File(it) }?.takeIf { it.isFile }
    val reportFile: File? get() = props?.getProperty("report")?.let { File(it) }

    /** The rclone binary the CI script downloaded (env.properties key `bin`); null in an older env file. */
    val binary: File? get() = props?.getProperty("bin")?.let { File(it) }?.takeIf { it.isFile }

    /** One bridge for all tests, started the way the app starts it: the tpslimit read-back is part of initialize. */
    val bridge: RcloneBridge by lazy {
        RcloneBridge(SimEngine(url), RcloneBridge.DEFAULT_TPS_LIMIT).also { runBlocking { it.initialize(configPath) } }
    }
}

/** The [RcloneEngine] seam (RcloneEngine.kt, the one door RcloneBridge.call goes through) over HTTP to `rclone rcd`. */
internal class SimEngine(private val baseUrl: String) : RcloneEngine {
    // rcd was started with the config and --tpslimit 12 by the CI script; the bridge's read-back (options/get) proves it.
    override fun initialize(configPath: String, tpsLimit: Double): String? = null

    override fun call(method: String, input: String): RcloneEngineResult {
        val connection = URL("$baseUrl/$method").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 180_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(input.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return RcloneEngineResult(status, text)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * A scenario that fails on the current code. The body must fail with an assertion; the test then passes and the
 * line goes to the report (and SIM.md). When the body passes, the bug is fixed: the test fails to say that the
 * marker has to go, so a fixed bug cannot stay hidden behind its marker.
 */
internal object KnownBug {
    fun expect(id: String, cause: String, body: () -> Unit) {
        val failure = try {
            body()
            null
        } catch (e: AssertionError) {
            e
        }
        if (failure == null) {
            throw AssertionError("KnownBug $id no longer reproduces ($cause): remove the KnownBug wrapper and its line in SIM.md")
        }
        val line = "KNOWNBUG $id reproduces | $cause | ${failure.message?.lineSequence()?.firstOrNull().orEmpty()}"
        println(line)
        SimEnv.reportFile?.appendText(line + "\n")
    }
}

internal fun assertSameSet(label: String, expected: Set<String>, actual: Set<String>) {
    if (expected == actual) return
    val missing = (expected - actual).sorted()
    val extra = (actual - expected).sorted()
    throw AssertionError(
        "$label: expected ${expected.size}, index holds ${actual.size}; missing ${missing.size} (e.g. ${missing.take(3)}), " +
            "unexpected ${extra.size} (e.g. ${extra.take(3)})",
    )
}

/** What is on disk under a fixture, the oracle of every count. Paths are relative to the remote's root. */
internal object SimFixtures {
    class Oracle(val files: Set<String>, val dirs: Set<String>) {
        val videos: Set<String> get() = files.filter { RcloneListing.isVideo(RclonePaths.name(it)) }.toSet()
        val subtitles: Set<String> get() = files.filter { RcloneListing.extension(RclonePaths.name(it)) in RcloneListing.SUBTITLE_EXTENSIONS }.toSet()
        val others: Set<String> get() = files - videos - subtitles
    }

    private fun files(dir: File): Set<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()

    private fun dirs(dir: File): Set<String> =
        dir.walkTopDown().filter { it.isDirectory && it != dir }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()

    fun of(dir: File) = Oracle(files(dir), dirs(dir))

    fun named(name: String) = of(File(SimEnv.data, name))

    /** The combine mounts up1 at pb-drop, up2 at Movies and up3 at Series (fixtures.sh). */
    fun combine(): Oracle {
        val mounts = listOf("pb-drop" to "up1", "Movies" to "up2", "Series" to "up3")
        val allFiles = mounts.flatMap { (mount, name) -> files(File(SimEnv.data, name)).map { "$mount/$it" } }.toSet()
        val allDirs = mounts.flatMap { (mount, name) -> listOf(mount) + dirs(File(SimEnv.data, name)).map { "$mount/$it" } }.toSet()
        return Oracle(allFiles, allDirs)
    }

    /** sim-alias is sim-plain:Movies. */
    fun alias(): Oracle = of(File(SimEnv.data, "plain/Movies"))

    /** sim-crypt shows the plain copy that fixtures.sh encrypted. */
    fun crypt(): Oracle = named("crypt-plain")

    val mutDir: File get() = File(SimEnv.data, "mut")

    /** Puts sim-mut back to its starting state: a.mkv, dir/b.mkv, dir/c.mkv and an empty later/. */
    fun resetMut() {
        mutDir.deleteRecursively()
        writeMut("a.mkv", "x")
        writeMut("dir/b.mkv", "x")
        writeMut("dir/c.mkv", "x")
        File(mutDir, "later").mkdirs()
    }

    fun writeMut(relative: String, text: String) {
        val file = File(mutDir, relative)
        file.parentFile.mkdirs()
        file.writeText(text)
    }

    fun deleteMut(relative: String) {
        File(mutDir, relative).delete()
    }
}

/** The store contract in memory (the same rules as MemoryIndexStore in the unit tests) plus the reads browse and search need. */
internal class SimIndexStore : RcloneIndexStore {
    private class Row(var entry: IndexEntry, var seen: Long)

    private class Task(val id: Long, val path: String, val recursive: Boolean, val subtree: Boolean)

    private class State {
        var run = 0L
        var running = false
        var last = 0L
        var files = 0L
        var pending = 0L
        val rows = LinkedHashMap<String, Row>()
        val tasks = ArrayList<Task>()
        val done = HashSet<Long>()
        val left = HashSet<String>()
        val listed = HashSet<String>()
        val warnings = ArrayList<IndexWarning>()
    }

    private val states = HashMap<String, State>()
    private var nextId = 1L

    private fun state(remote: String): State = states.getOrPut(remote) { State() }

    private fun hit(remote: String, e: IndexEntry) =
        IndexHit(remote, e.path, e.name, e.size, e.title, e.year, e.season, e.episode, e.badges)

    // ---- what the tests read ----------------------------------------------------------------------------------

    fun paths(remote: String): Set<String> = states[remote]?.rows?.keys?.toSet().orEmpty()

    fun entries(remote: String): List<IndexEntry> = states[remote]?.rows?.values?.map { it.entry }.orEmpty()

    fun listedFolders(remote: String): Set<String> = states[remote]?.listed?.toSet().orEmpty()

    // ---- RcloneIndexStore ---------------------------------------------------------------------------------------

    override fun status(remote: String): IndexStatus {
        val s = states[remote] ?: return IndexStatus(IndexRunState.None, 0, 0, 0, 0)
        return IndexStatus(if (s.running) IndexRunState.Running else IndexRunState.Idle, s.run, s.last, s.files, s.pending, leftFolders = s.left.size.toLong())
    }

    override fun leftFolders(remote: String): Long = states[remote]?.left?.size?.toLong() ?: 0L

    override fun folderListed(remote: String, folder: String): Boolean = states[remote]?.listed?.contains(folder) == true

    override fun beginRun(remote: String, nowMs: Long): Long {
        val s = state(remote)
        s.run += 1
        s.running = true
        s.tasks.clear()
        s.done.clear()
        s.tasks += Task(nextId++, "", false, false)
        s.pending = 1
        return s.run
    }

    override fun nextTask(remote: String, run: Long): CrawlTask? = nextTasks(remote, run, 1).firstOrNull()

    override fun nextTasks(remote: String, run: Long, limit: Int): List<CrawlTask> {
        val s = states[remote] ?: return emptyList()
        return s.tasks.filter { it.id !in s.done }.take(limit).map { CrawlTask(it.id, it.path, it.recursive, it.subtree) }
    }

    override fun commit(
        remote: String,
        run: Long,
        task: CrawlTask,
        entries: List<IndexEntry>,
        folders: List<Pair<String, Boolean>>,
        listed: List<String>,
        subtree: Boolean,
    ): IndexCommit {
        val s = state(remote)
        var added = 0
        var changed = 0
        for (entry in entries) {
            val row = s.rows[entry.path]
            when (RcloneIndexDiff.classify(row?.entry, entry)) {
                IndexChange.Added -> {
                    added++
                    s.rows[entry.path] = Row(entry, run)
                }
                IndexChange.Changed -> {
                    changed++
                    row!!.entry = entry
                    row.seen = run
                }
                IndexChange.Unchanged -> row!!.seen = run
            }
        }
        for ((path, recursive) in folders) {
            s.tasks += Task(nextId++, path, recursive, subtree)
            if (path !in s.listed) s.left += path
        }
        s.listed += task.path
        s.listed.addAll(listed)
        s.left.remove(task.path)
        s.left.removeAll(listed.toSet())
        s.done += task.id
        s.pending += folders.size - 1
        return IndexCommit(added, changed)
    }

    override fun finish(remote: String, run: Long, nowMs: Long, complete: Boolean): Int {
        val s = state(remote)
        val stale = s.rows.filterValues { it.seen < run }.keys.toList()
        stale.forEach { s.rows.remove(it) }
        s.running = false
        if (complete) s.last = nowMs
        s.pending = 0
        s.files = s.rows.values.count { it.entry.kind == INDEX_KIND_VIDEO }.toLong()
        s.tasks.clear()
        return stale.size
    }

    override fun skip(remote: String, run: Long, task: CrawlTask, path: String) {
        val s = state(remote)
        s.rows.values.filter { path.isEmpty() || it.entry.path.startsWith("$path/") }.forEach { it.seen = run }
        s.done += task.id
        s.pending -= 1
    }

    override fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long) {
        val s = state(remote)
        s.warnings += IndexWarning(remote, path, chars, nowMs)
        s.left += path
        s.listed.remove(path)
    }

    override fun warnings(remote: String): List<IndexWarning> = states[remote]?.warnings?.toList().orEmpty()

    override fun recordLive(remote: String, folder: String, entries: List<IndexEntry>, subfolders: List<String>, nowMs: Long) {
        val s = state(remote)
        for (entry in entries) s.rows[entry.path] = Row(entry, s.run)
        s.listed += folder
        s.left.remove(folder)
        for (name in subfolders) {
            val path = RclonePaths.join(folder, name)
            if (path !in s.listed) s.left += path
        }
    }

    override fun search(query: String, remotes: Collection<String>, limit: Int): List<IndexHit> {
        val needle = query.trim().lowercase()
        return remotes.flatMap { remote ->
            states[remote]?.rows?.values.orEmpty()
                .filter { it.entry.kind == INDEX_KIND_VIDEO && it.entry.name.lowercase().contains(needle) }
                .sortedBy { it.entry.path }
                .map { hit(remote, it.entry) }
        }.take(limit)
    }

    override fun children(remote: String, folder: String, limit: Int): IndexChildren {
        val s = states[remote] ?: return IndexChildren(emptyList(), emptyList())
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val videos = ArrayList<IndexHit>()
        val folders = HashSet<String>()
        for (row in s.rows.values) {
            val e = row.entry
            if (e.kind != INDEX_KIND_VIDEO || !e.path.startsWith(prefix)) continue
            val rest = e.path.removePrefix(prefix)
            if ('/' in rest) folders += rest.substringBefore('/') else videos += hit(remote, e)
        }
        return IndexChildren(folders.sortedWith(RcloneListing.naturalOrder), videos.sortedBy { it.path })
    }

    // The browse rows: videos and, like RcloneArchiveRows.browseKindSql, the archives the index stored as other files.
    override fun childVideos(remote: String, folder: String, offset: Int, limit: Int, archives: Boolean): List<IndexHit> {
        val s = states[remote] ?: return emptyList()
        return s.rows.values.map { it.entry }
            .filter {
                RclonePaths.parent(it.path) == folder &&
                    (it.kind == INDEX_KIND_VIDEO || (archives && it.kind == INDEX_KIND_OTHER && RcloneArchiveRows.isArchive(it.name)))
            }
            .sortedWith(compareBy<IndexEntry> { RcloneSortKey.of(it.name) }.thenBy { it.name })
            .drop(offset)
            .take(limit)
            .map { hit(remote, it) }
    }

    override fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> {
        val s = states[remote] ?: return emptyList()
        return (s.listed + s.left)
            .filter { it.isNotEmpty() && RclonePaths.parent(it) == folder }
            .map { RclonePaths.name(it) }
            .distinct()
            .sortedWith(RcloneListing.naturalOrder)
            .drop(offset)
            .take(limit)
    }

    override fun video(remote: String, path: String): IndexHit? =
        states[remote]?.rows?.get(path)?.entry?.takeIf { it.kind == INDEX_KIND_VIDEO }?.let { hit(remote, it) }

    override fun remotes(): List<String> = states.keys.sorted()

    override fun clear(remote: String) {
        states.remove(remote)
    }

    override fun close() = Unit
}

internal class IndexOutcome(val store: SimIndexStore, val result: IndexRunResult)

internal object SimIndex {
    /** One run of the real indexer over the real bridge (what RcloneIndexing.runOne builds, minus the singleton). */
    fun run(remote: String, store: SimIndexStore = SimIndexStore(), full: Boolean = true): IndexOutcome = runBlocking {
        val indexer = RcloneIndexer(store, BridgeIndexSource(SimEnv.bridge)) { System.currentTimeMillis() }
        IndexOutcome(store, indexer.run(remote, full))
    }

    fun indexer(store: SimIndexStore): RcloneIndexer = RcloneIndexer(store, BridgeIndexSource(SimEnv.bridge)) { System.currentTimeMillis() }
}

/** The browse and download flows of the app's singletons, repeated step for step over the real bridge. */
internal object SimApp {
    private const val LIST_TIMEOUT_MS = 60_000L
    private const val PAGE = 1000

    /** One live folder listing: RcloneLibrary.fetch (RcloneLibrary.kt:325-345) without the disk cache. */
    suspend fun liveList(remote: String, path: String): RcloneFolder {
        val bridge = SimEnv.bridge
        val request = RcloneListing.request(remote, path, RcloneFeatures.skipModTime(bridge.features.of(remote)))
        return RcloneListing.parse(bridge.rpcWithin(RcloneRpcPolicy.LIST, request, LIST_TIMEOUT_MS))
    }

    /** RcloneDiscover.liveView (RcloneDiscover.kt:557-568): live listing, written through into the index, shown. */
    suspend fun liveView(store: SimIndexStore, remote: String, folder: String): CloudFolderView {
        val listing = liveList(remote, folder)
        store.recordLive(remote, folder, RcloneLiveLogic.entriesFor(folder, listing), listing.folders, System.currentTimeMillis())
        return RcloneLiveLogic.view(remote, folder, listing, emptyList())
    }

    /** RcloneDiscover.indexView (RcloneDiscover.kt:549-556), first page. */
    fun indexView(store: SimIndexStore, remote: String, folder: String): CloudFolderView =
        CloudFolderView(store.childFolders(remote, folder, 0, PAGE), store.childVideos(remote, folder, 0, PAGE, archives = true))

    /** RcloneDiscover.folderView (RcloneDiscover.kt:517-547): index for a folder it listed OK, else live; an empty index read asks the remote. */
    suspend fun folderView(store: SimIndexStore, remote: String, folder: String, force: Boolean = false): CloudFolderView {
        if (RcloneLiveLogic.useLive(store.folderListed(remote, folder), force)) return liveView(store, remote, folder)
        val fromIndex = indexView(store, remote, folder)
        if (RcloneLiveLogic.retryLive(fromIndex)) return liveView(store, remote, folder)
        return fromIndex
    }

    /** RcloneFolderSource.children (RcloneFolderDownload.kt:72-85): the real resolve rule with the live and index reads of the app. */
    suspend fun folderChildren(store: SimIndexStore, remote: String, folder: String): IndexChildren = RcloneFolderSource.resolve(
        listed = store.folderListed(remote, folder),
        live = {
            val view = RcloneLiveLogic.view(remote, folder, liveList(remote, folder), emptyList())
            IndexChildren(view.folders, view.videos)
        },
        index = { store.children(remote, folder, Int.MAX_VALUE) },
    )

    /** RcloneLibrary.listForDownload: the same slice walk (RcloneDownloadWalk) over the real bridge. */
    suspend fun listForDownload(remote: String, folder: String, includeSubfolders: Boolean): List<IndexHit> {
        val depth = if (includeSubfolders) RcloneRpcPolicy.MAX_LIST_DEPTH else 1
        return RcloneDownloadWalk.videos(remote, folder, depth, includeSubfolders, 200) { base ->
            SimEnv.bridge.rpcWithin(RcloneRpcPolicy.LIST, RcloneIndexListing.sliceRequest(remote, base, depth), LIST_TIMEOUT_MS)
        } ?: error("listForDownload failed")
    }
}

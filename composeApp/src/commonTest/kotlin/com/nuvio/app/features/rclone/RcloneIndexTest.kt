package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private const val DAY = RcloneIndexPolicy.RECHECK_INTERVAL_MS

private fun video(path: String, size: Long = 100, mod: Long = 1, version: Int = RcloneNameParser.VERSION) =
    IndexEntry(path, RclonePaths.name(path), size, mod, INDEX_KIND_VIDEO, title = RclonePaths.name(path), parserVersion = version)

private fun status(state: IndexRunState, last: Long = 0) = IndexStatus(state, 1, last, 0, 0)

class RcloneIndexDiffTest {
    @Test
    fun newRowIsAdded() {
        assertEquals(IndexChange.Added, RcloneIndexDiff.classify(null, video("a.mkv")))
    }

    @Test
    fun sameSizeAndTimeIsUnchanged() {
        assertEquals(IndexChange.Unchanged, RcloneIndexDiff.classify(video("a.mkv"), video("a.mkv")))
    }

    @Test
    fun sizeTimeOrParserVersionChangesTheRow() {
        assertEquals(IndexChange.Changed, RcloneIndexDiff.classify(video("a.mkv"), video("a.mkv", size = 101)))
        assertEquals(IndexChange.Changed, RcloneIndexDiff.classify(video("a.mkv"), video("a.mkv", mod = 2)))
        assertEquals(IndexChange.Changed, RcloneIndexDiff.classify(video("a.mkv", version = 0), video("a.mkv")))
    }

    @Test
    fun recheckIsDueAfterADayOrWhenUnfinished() {
        val now = 10 * DAY
        assertFalse(RcloneIndexPolicy.isDue(status(IndexRunState.None), now))
        assertTrue(RcloneIndexPolicy.isDue(status(IndexRunState.Running, now), now))
        assertFalse(RcloneIndexPolicy.isDue(status(IndexRunState.Idle, now - DAY + 1), now))
        assertTrue(RcloneIndexPolicy.isDue(status(IndexRunState.Idle, now - DAY), now))
        assertTrue(RcloneIndexPolicy.isDue(status(IndexRunState.Idle, 0), now))
    }

    @Test
    fun ageUnits() {
        assertEquals(RcloneIndexAge.Now, RcloneIndexAge.of(30_000))
        assertEquals(RcloneIndexAge.Minutes(5), RcloneIndexAge.of(5 * 60_000L))
        assertEquals(RcloneIndexAge.Hours(3), RcloneIndexAge.of(3 * 3_600_000L + 5))
        assertEquals(RcloneIndexAge.Days(3), RcloneIndexAge.of(3 * DAY))
        assertEquals(RcloneIndexAge.Now, RcloneIndexAge.of(-5))
    }

    @Test
    fun countsAreGrouped() {
        assertEquals("0", formatCount(0))
        assertEquals("999", formatCount(999))
        assertEquals("1,000", formatCount(1000))
        assertEquals("120,345", formatCount(120_345))
        assertEquals("1,234,567", formatCount(1_234_567))
    }
}

/** The store's contract in memory: stamped rows, a folder queue and the delete-what-was-not-seen finish. */
private class MemoryIndexStore : RcloneIndexStore {
    class Row(var entry: IndexEntry, var seen: Long)

    class Run(var run: Long, var running: Boolean, var last: Long, var files: Long, var pending: Long)

    val files = HashMap<String, Row>()
    val runs = HashMap<String, Run>()
    val tasks = ArrayList<Triple<Long, String, Boolean>>() // id, path, recursive
    val done = HashSet<Long>()
    private var nextId = 1L

    private fun key(remote: String, path: String) = "$remote\u0000$path"

    fun paths(remote: String) = files.filterKeys { it.startsWith("$remote\u0000") }.values.map { it.entry.path }.sorted()

    override fun status(remote: String): IndexStatus {
        val r = runs[remote] ?: return IndexStatus(IndexRunState.None, 0, 0, 0, 0)
        return IndexStatus(if (r.running) IndexRunState.Running else IndexRunState.Idle, r.run, r.last, r.files, r.pending)
    }

    override fun beginRun(remote: String, nowMs: Long): Long {
        val previous = runs[remote]
        val run = (previous?.run ?: 0) + 1
        tasks.clear()
        done.clear()
        runs[remote] = Run(run, true, previous?.last ?: 0, previous?.files ?: 0, 1)
        tasks += Triple(nextId++, "", false)
        return run
    }

    override fun nextTask(remote: String, run: Long): CrawlTask? =
        tasks.firstOrNull { it.first !in done }?.let { CrawlTask(it.first, it.second, it.third) }

    override fun commit(
        remote: String,
        run: Long,
        task: CrawlTask,
        entries: List<IndexEntry>,
        folders: List<Pair<String, Boolean>>,
    ): IndexCommit {
        var added = 0
        var changed = 0
        for (entry in entries) {
            val row = files[key(remote, entry.path)]
            when (RcloneIndexDiff.classify(row?.entry, entry)) {
                IndexChange.Added -> {
                    added++
                    files[key(remote, entry.path)] = Row(entry, run)
                    if (entry.kind == INDEX_KIND_VIDEO) runs.getValue(remote).files++
                }
                IndexChange.Changed -> {
                    changed++
                    row!!.entry = entry
                    row.seen = run
                }
                IndexChange.Unchanged -> row!!.seen = run
            }
        }
        folders.forEach { (path, recursive) -> tasks += Triple(nextId++, path, recursive) }
        done += task.id
        runs.getValue(remote).pending += folders.size - 1
        return IndexCommit(added, changed)
    }

    override fun finish(remote: String, run: Long, nowMs: Long): Int {
        val stale = files.filter { it.key.startsWith("$remote\u0000") && it.value.seen < run }.keys
        stale.forEach { files.remove(it) }
        val r = runs.getValue(remote)
        r.running = false
        r.last = nowMs
        r.pending = 0
        r.files = files.filterKeys { it.startsWith("$remote\u0000") }.values.count { it.entry.kind == INDEX_KIND_VIDEO }.toLong()
        tasks.clear()
        return stale.size
    }

    override fun search(query: String, remotes: Collection<String>, limit: Int): List<IndexHit> = emptyList()

    override fun remotes(): List<String> = runs.keys.sorted()

    override fun clear(remote: String) {
        runs.remove(remote)
    }

    override fun close() = Unit
}

/** A remote as a tree of folder -> entries, counting calls and optionally failing on a path. */
private class FakeIndexSource(
    private val tree: Map<String, List<String>>, // folder path -> child names; a name ending "/" is a folder
    private val listR: Boolean,
    private val failOn: String? = null,
    private val missing: Set<String> = emptySet(),
) : RcloneIndexSource {
    val calls = ArrayList<String>()
    var fsInfoCalls = 0
    var failOnce = failOn != null

    override suspend fun supportsListR(remote: String): Boolean {
        fsInfoCalls++
        return listR
    }

    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        calls += (if (recursive) "R:" else "L:") + path
        if (failOnce && path == failOn) {
            failOnce = false
            throw RcloneRpcException("operations/list", 500, "timeout")
        }
        if (path in missing) throw RcloneRpcException("operations/list", 500, "directory not found")
        val entries = ArrayList<IndexEntry>()
        val folders = ArrayList<String>()
        fun walk(folder: String, deep: Boolean) {
            for (child in tree[folder].orEmpty()) {
                if (child.endsWith("/")) {
                    val sub = RclonePaths.join(folder, child.removeSuffix("/"))
                    if (deep) walk(sub, true) else folders += sub
                } else {
                    entries += video(RclonePaths.join(folder, child))
                }
            }
        }
        walk(path, recursive)
        return IndexPage(entries, folders)
    }
}

class RcloneIndexerTest {
    private val tree = mapOf(
        "" to listOf("root.mkv", "A/", "B/"),
        "A" to listOf("a1.mkv", "a2.mkv", "S/"),
        "A/S" to listOf("deep.mkv"),
        "B" to listOf("b1.mkv"),
    )

    @Test
    fun walksBreadthFirstOneFolderPerCallWithoutListR() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, listR = false)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "L:A", "L:B", "L:A/S"), source.calls)
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
        assertEquals(5, result.added)
        assertEquals(4, result.folders)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(5, store.status("r").files)
    }

    @Test
    fun listsEachTopLevelFolderInOneCallWithListR() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, listR = true)
        RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "R:A", "R:B"), source.calls)
        assertEquals(5, store.paths("r").size)
    }

    @Test
    fun aFailedRunResumesFromItsCheckpointWithoutRelisting() = runTest {
        val store = MemoryIndexStore()
        val first = FakeIndexSource(tree, listR = false, failOn = "B")
        assertFailsWith<RcloneRpcException> { RcloneIndexer(store, first) { 5L }.run("r") }
        // Root and A were committed; B is still queued, the run is open.
        assertEquals(listOf("L:", "L:A", "L:B"), first.calls)
        assertEquals(IndexRunState.Running, store.status("r").state)
        assertEquals(listOf("A/a1.mkv", "A/a2.mkv", "root.mkv"), store.paths("r"))

        val second = FakeIndexSource(tree, listR = false)
        val result = RcloneIndexer(store, second) { 9L }.run("r")
        // Only what was still queued: B, then A/S which A's listing had queued. Root and A are not listed again.
        assertEquals(listOf("L:B", "L:A/S"), second.calls)
        assertEquals(1, store.status("r").run)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(9L, store.status("r").lastCompleteMs)
        assertEquals(2, result.added)
        assertEquals(5, store.paths("r").size)
    }

    @Test
    fun cancellationLeavesTheRunResumable() = runTest {
        val store = MemoryIndexStore()
        val source = object : RcloneIndexSource {
            override suspend fun supportsListR(remote: String) = false
            override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
                if (path == "A") throw kotlinx.coroutines.CancellationException("stop")
                return FakeIndexSource(tree, false).list(remote, path, recursive)
            }
        }
        assertFailsWith<kotlinx.coroutines.CancellationException> { RcloneIndexer(store, source) { 1L }.run("r") }
        assertEquals(IndexRunState.Running, store.status("r").state)
        assertEquals("A", store.nextTask("r", 1)?.path)
    }

    @Test
    fun recheckAppliesTheDiff() = runTest {
        val store = MemoryIndexStore()
        RcloneIndexer(store, FakeIndexSource(tree, listR = false)) { 1L }.run("r")
        assertEquals(1, store.status("r").run)

        val changed = mapOf(
            "" to listOf("root.mkv", "A/", "C/"),
            "A" to listOf("a1.mkv", "new.mkv"),
            "C" to listOf("c1.mkv"),
        )
        val source = FakeIndexSource(changed, listR = false)
        val result = RcloneIndexer(store, source) { 2L }.run("r")
        assertEquals(2, store.status("r").run)
        // New: new.mkv, c1.mkv. Gone: a2.mkv, A/S/deep.mkv, B/b1.mkv. Unchanged rows are only re-stamped.
        assertEquals(2, result.added)
        assertEquals(0, result.changed)
        assertEquals(3, result.removed)
        assertEquals(listOf("A/a1.mkv", "A/new.mkv", "C/c1.mkv", "root.mkv"), store.paths("r"))
        assertEquals(4, store.status("r").files)
    }

    @Test
    fun aFolderThatVanishedMidRunCountsAsEmpty() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, listR = false, missing = setOf("B"))
        RcloneIndexer(store, source) { 1L }.run("r")
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "root.mkv"), store.paths("r"))
        assertEquals(IndexRunState.Idle, store.status("r").state)
    }

    @Test
    fun listRProbeFailureFallsBackToTheBreadthFirstWalk() = runTest {
        val store = MemoryIndexStore()
        val inner = FakeIndexSource(tree, listR = true)
        val source = object : RcloneIndexSource {
            override suspend fun supportsListR(remote: String): Boolean = throw RcloneRpcException("operations/fsinfo", 500, "boom")
            override suspend fun list(remote: String, path: String, recursive: Boolean) = inner.list(remote, path, recursive)
        }
        RcloneIndexer(store, source) { 1L }.run("r")
        assertEquals(5, store.paths("r").size)
        assertEquals(listOf("L:", "L:A", "L:B", "L:A/S"), inner.calls)
    }
}

package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

private const val DAY = RcloneIndexPolicy.RECHECK_INTERVAL_MS

internal fun video(path: String, size: Long = 100, mod: Long = 1, version: Int = RcloneNameParser.VERSION) =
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
internal open class MemoryIndexStore : RcloneIndexStore {
    class Row(var entry: IndexEntry, var seen: Long)

    class Run(var run: Long, var running: Boolean, var last: Long, var files: Long, var pending: Long)

    val files = HashMap<String, Row>()
    val runs = HashMap<String, Run>()
    val tasks = ArrayList<Triple<Long, String, Boolean>>() // id, path, recursive
    val done = HashSet<Long>()
    private var nextId = 1L

    /** Ids of whole-subtree tasks (the ListR strategy). */
    val subtreeIds = HashSet<Long>()

    /** Folders that are pending or skipped (not listed OK), like the real store's folder state. */
    val left = HashSet<String>()

    /** Folders marked listed OK, from the task path and the answer's completed folders. */
    val listedPaths = HashSet<String>()

    /** What the last finish was told: complete or not. */
    var lastFinishComplete: Boolean? = null

    private fun task(row: Triple<Long, String, Boolean>) = CrawlTask(row.first, row.second, row.third, row.first in subtreeIds)

    override fun leftFolders(remote: String): Long = left.size.toLong()

    private fun key(remote: String, path: String) = "$remote\u0000$path"

    fun paths(remote: String) = files.filterKeys { it.startsWith("$remote\u0000") }.values.map { it.entry.path }.sorted()

    override fun status(remote: String): IndexStatus {
        val r = runs[remote] ?: return IndexStatus(IndexRunState.None, 0, 0, 0, 0)
        return IndexStatus(if (r.running) IndexRunState.Running else IndexRunState.Idle, r.run, r.last, r.files, r.pending, leftFolders = left.size.toLong())
    }

    override fun beginRun(remote: String, nowMs: Long): Long {
        val previous = runs[remote]
        val run = (previous?.run ?: 0) + 1
        tasks.clear()
        done.clear()
        runs[remote] = Run(run, true, previous?.last ?: 0, previous?.files ?: 0, 1)
        tasks += Triple(nextId++, "", false)
        subtreeIds.clear()
        return run
    }

    override fun nextTask(remote: String, run: Long): CrawlTask? =
        tasks.firstOrNull { it.first !in done }?.let { task(it) }

    override fun nextTasks(remote: String, run: Long, limit: Int): List<CrawlTask> =
        tasks.filter { it.first !in done }.take(limit).map { task(it) }

    /** Warnings as recorded: path, code or chars, retryLater. */
    val recorded = ArrayList<Triple<String, Long, Boolean>>()

    override fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long, retryLater: Boolean) {
        recorded += Triple(path, chars, retryLater)
        left += path
        listedPaths -= path
    }

    override fun skip(remote: String, run: Long, task: CrawlTask, path: String) {
        // Keeps the rows below the folder alive for this run and closes the task, like the real store.
        files.filter { it.key.startsWith("$remote\u0000") && (path.isEmpty() || it.value.entry.path.startsWith("$path/")) }.values.forEach { it.seen = run }
        done += task.id
        runs.getValue(remote).pending -= 1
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
        folders.forEach { (path, recursive) ->
            if (subtree) subtreeIds += nextId
            tasks += Triple(nextId++, path, recursive)
            if (path !in listedPaths) left += path
        }
        listedPaths += task.path
        listedPaths += listed
        left -= task.path
        left.removeAll(listed.toSet())
        done += task.id
        runs.getValue(remote).pending += folders.size - 1
        return IndexCommit(added, changed)
    }

    override fun finish(remote: String, run: Long, nowMs: Long, complete: Boolean): Int {
        lastFinishComplete = complete
        val stale = files.filter { it.key.startsWith("$remote\u0000") && it.value.seen < run }.keys
        stale.forEach { files.remove(it) }
        val r = runs.getValue(remote)
        r.running = false
        if (complete) r.last = nowMs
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

/**
 * A remote as a tree of folder -> entries, counting calls and optionally failing on a path. A [recursive] call is a
 * slice of [RcloneIndexListing.SLICE_DEPTH] levels, answered the way rclone does: everything down to that depth,
 * the folders at the cut returned for the next call. [wide] paths report an oversized raw entry count.
 */
internal class FakeIndexSource(
    private val tree: Map<String, List<String>>, // folder path -> child names; a name ending "/" is a folder
    private val failOn: String? = null,
    private val missing: Set<String> = emptySet(),
    private val wide: Set<String> = emptySet(),
    /** Paths whose answer is over the size limit, for a recursive call only when [oversizeSlices], else always. */
    private val oversize: Set<String> = emptySet(),
    private val oversizeSlices: Boolean = false,
    /** Paths whose recursive call throws [RcloneTimeoutException]; one-level calls too when [timeoutLevels]. */
    private val timeoutSlices: Set<String> = emptySet(),
    private val timeoutLevels: Boolean = false,
    private val failText: String = "internal error",
    /** Paths that always fail (every call, slice or level) with this text and HTTP status. */
    private val failPaths: Map<String, String> = emptyMap(),
    private val failStatus: Int = 500,
    /** Called at the start of every list call; a test hook (a delay, a counter). */
    private val onCall: suspend (String) -> Unit = {},
    /** The backend has ListR: the indexer lists whole subtrees ("T:" calls). */
    private val listR: Boolean = false,
    /** Subtrees whose one-call answer is over the size limit, or that fail with a timeout. */
    private val subtreeOversize: Set<String> = emptySet(),
    private val subtreeTimeouts: Set<String> = emptySet(),
) : RcloneIndexSource {
    override suspend fun supportsListR(remote: String) = listR

    override suspend fun listSubtree(remote: String, path: String): IndexPage {
        calls += "T:$path"
        onCall(path)
        if (path in subtreeTimeouts) throw RcloneTimeoutException("operations/list", 300_000)
        if (path in subtreeOversize) return IndexPage(emptyList(), emptyList(), 0, 99_000_000)
        failPaths[path]?.let { throw RcloneRpcException("operations/list", failStatus, it) }
        return answer(path, RcloneIndexListing.SUBTREE_DEPTH)
    }

    val calls = ArrayList<String>()
    var failOnce = failOn != null
    var biggestPage = 0

    override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
        calls += (if (recursive) "S:" else "L:") + path
        onCall(path)
        failPaths[path]?.let { throw RcloneRpcException("operations/list", failStatus, it) }
        if (failOnce && path == failOn) {
            failOnce = false
            throw RcloneRpcException("operations/list", 500, failText)
        }
        if (path in timeoutSlices && (recursive || timeoutLevels)) throw RcloneTimeoutException("operations/list", 120_000)
        if (path in oversize && (recursive || !oversizeSlices)) return IndexPage(emptyList(), emptyList(), 0, 99_000_000)
        if (path in missing) throw RcloneRpcException("operations/list", 500, "directory not found")
        val depth = if (recursive) RcloneIndexListing.SLICE_DEPTH else 1
        val page = answer(path, depth)
        if (path in wide) return IndexPage(page.entries, page.folders, RcloneIndexListing.WIDE_PAGE + 1, listed = page.listed)
        return page
    }

    private fun answer(path: String, depth: Int): IndexPage {
        val entries = ArrayList<IndexEntry>()
        val folders = ArrayList<String>()
        val listed = ArrayList<String>()
        var raw = 0
        fun walk(folder: String, level: Int) {
            for (child in tree[folder].orEmpty()) {
                raw++
                if (child.endsWith("/")) {
                    val sub = RclonePaths.join(folder, child.removeSuffix("/"))
                    if (level == depth) {
                        folders += sub
                    } else {
                        listed += sub
                        walk(sub, level + 1)
                    }
                } else if (child.endsWith(".mkv")) {
                    entries += video(RclonePaths.join(folder, child))
                } else {
                    entries += IndexEntry(RclonePaths.join(folder, child), child, 10, 1, INDEX_KIND_OTHER)
                }
            }
        }
        walk(path, 1)
        biggestPage = maxOf(biggestPage, raw)
        return IndexPage(entries, folders, raw, listed = listed)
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
    fun aRootThatListsNothingIsFlaggedEmpty() = runTest {
        val result = RcloneIndexer(MemoryIndexStore(), FakeIndexSource(emptyMap())) { 5L }.run("r")
        assertTrue(result.rootEmpty)
    }

    @Test
    fun aRootWithOnlyFoldersOrNoVideosIsNotFlaggedEmpty() = runTest {
        val folders = RcloneIndexer(MemoryIndexStore(), FakeIndexSource(mapOf("" to listOf("A/"), "A" to emptyList()))) { 5L }.run("r")
        assertFalse(folders.rootEmpty)
        val excluded = RcloneIndexer(MemoryIndexStore(), FakeIndexSource(mapOf("" to listOf("A/"), "A" to listOf("a.mkv")))) { 5L }
        excluded.excluded = { listOf("A") }
        val result = excluded.run("r")
        assertFalse(result.rootEmpty)
        assertEquals(0, result.added)
    }

    @Test
    fun anExcludedFolderIsNeverListedAndItsRowsAreDropped() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree)
        val indexer = RcloneIndexer(store, source) { 5L }
        indexer.excluded = { listOf("A") }
        indexer.run("r")
        assertEquals(listOf("L:", "S:B"), source.calls)
        assertEquals(listOf("B/b1.mkv", "root.mkv"), store.paths("r"))
    }

    @Test
    fun aFolderInsideASliceIsFilteredOutOfTheAnswer() = runTest {
        val store = MemoryIndexStore()
        val indexer = RcloneIndexer(store, FakeIndexSource(tree)) { 5L }
        indexer.excluded = { remote -> if (remote == "r") listOf("A/S") else emptyList() }
        indexer.run("r")
        assertEquals(listOf("A/a1.mkv", "A/a2.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
    }

    @Test
    fun slicesTheTreeBelowTheRootInBoundedCalls() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        // Root one level, then A and B as two-level slices; A/S is inside A's slice, so it is not listed again.
        assertEquals(listOf("L:", "S:A", "S:B"), source.calls)
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
        assertEquals(5, result.added)
        assertEquals(3, result.folders)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(5, store.status("r").files)
    }

    @Test
    fun foldersAtTheCutOfASliceBecomeTheNextSlices() = runTest {
        val deepTree = mapOf(
            "" to listOf("A/"),
            "A" to listOf("B/"),
            "A/B" to listOf("C/", "b.mkv"),
            "A/B/C" to listOf("D/", "c.mkv"),
            "A/B/C/D" to listOf("d.mkv"),
        )
        val store = MemoryIndexStore()
        val source = FakeIndexSource(deepTree)
        RcloneIndexer(store, source) { 5L }.run("r")
        // A's slice reaches A and A/B; A/B/C is the cut. Its slice reaches C and D.
        assertEquals(listOf("L:", "S:A", "S:A/B/C"), source.calls)
        assertEquals(listOf("A/B/C/D/d.mkv", "A/B/C/c.mkv", "A/B/b.mkv"), store.paths("r"))
    }

    @Test
    fun aWideListingSendsItsFoldersDownOneLevelAtATime() = runTest {
        val nested = mapOf(
            "" to listOf("A/", "B/"),
            "A" to listOf("a.mkv", "S/"),
            "A/S" to listOf("T/"),
            "A/S/T" to listOf("t.mkv"),
            "B" to listOf("b.mkv"),
        )
        val store = MemoryIndexStore()
        val source = FakeIndexSource(nested, wide = setOf("A"))
        RcloneIndexer(store, source) { 5L }.run("r")
        // A's slice came back too wide, so the folder at its cut is walked as a one-level folder; B stays a slice.
        assertEquals(listOf("L:", "S:A", "S:B", "L:A/S/T"), source.calls)
        assertEquals(3, store.paths("r").size)
    }

    @Test
    fun aWideRootWalksEveryTopLevelFolderOneLevelAtATime() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, wide = setOf(""))
        RcloneIndexer(store, source) { 5L }.run("r")
        // Back to slices as soon as a listing is narrow again: A has three entries, so A/S is a slice.
        assertEquals(listOf("L:", "L:A", "L:B", "S:A/S"), source.calls)
        assertEquals(5, store.paths("r").size)
    }

    @Test
    fun noSliceCarriesMoreThanItsBoundOfRawEntries() = runTest {
        // 40 top-level folders of 30 files: each slice is 30 entries however many folders there are.
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 40).map { "F$it/" }
        for (i in 0 until 40) big["F$i"] = (0 until 30).map { "f$it.mkv" }
        val store = MemoryIndexStore()
        val source = FakeIndexSource(big)
        RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(1200, store.paths("r").size)
        assertEquals(41, source.calls.size)
        assertTrue(source.biggestPage <= 40)
    }

    @Test
    fun aFailedRunResumesFromItsCheckpointWithoutRelisting() = runTest {
        val store = MemoryIndexStore()
        // A dead sign-in ends the run: every other folder would fail the same way.
        val first = FakeIndexSource(tree, failPaths = mapOf("B" to "401 Unauthorized"))
        assertFailsWith<RcloneRpcException> { RcloneIndexer(store, first) { 5L }.run("r") }
        // Root and A's slice were committed; B is still queued, the run is open.
        assertEquals(listOf("L:", "S:A", "S:B"), first.calls)
        assertEquals(IndexRunState.Running, store.status("r").state)
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "root.mkv"), store.paths("r"))

        val second = FakeIndexSource(tree)
        val result = RcloneIndexer(store, second) { 9L }.run("r")
        // Only what was still queued: B. Root and A are not listed again.
        assertEquals(listOf("S:B"), second.calls)
        assertEquals(1, store.status("r").run)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(9L, store.status("r").lastCompleteMs)
        assertEquals(1, result.added)
        assertEquals(5, store.paths("r").size)
    }

    @Test
    fun cancellationLeavesTheRunResumable() = runTest {
        val store = MemoryIndexStore()
        val source = object : RcloneIndexSource {
            override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
                if (path == "A") throw kotlinx.coroutines.CancellationException("stop")
                return FakeIndexSource(tree).list(remote, path, recursive)
            }
        }
        assertFailsWith<kotlinx.coroutines.CancellationException> { RcloneIndexer(store, source) { 1L }.run("r") }
        assertEquals(IndexRunState.Running, store.status("r").state)
        assertEquals("A", store.nextTask("r", 1)?.path)
    }

    @Test
    fun recheckAppliesTheDiff() = runTest {
        val store = MemoryIndexStore()
        RcloneIndexer(store, FakeIndexSource(tree)) { 1L }.run("r")
        assertEquals(1, store.status("r").run)

        val changed = mapOf(
            "" to listOf("root.mkv", "A/", "C/"),
            "A" to listOf("a1.mkv", "new.mkv"),
            "C" to listOf("c1.mkv"),
        )
        val source = FakeIndexSource(changed)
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
        val source = FakeIndexSource(tree, missing = setOf("B"))
        RcloneIndexer(store, source) { 1L }.run("r")
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "root.mkv"), store.paths("r"))
        assertEquals(IndexRunState.Idle, store.status("r").state)
    }

    @Test
    fun aMissingRootIsAnErrorNotAnEmptyRemote() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, missing = setOf(""))
        val failure = runCatching { RcloneIndexer(store, source) { 1L }.run("r") }.exceptionOrNull()
        assertTrue(failure is RcloneRpcException)
        assertEquals(0, store.status("r").files)
        assertNotEquals(IndexRunState.Idle, store.status("r").state)
    }

    @Test
    fun aSliceThatTimesOutIsListedOneLevelInstead() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, timeoutSlices = setOf("B"))
        RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "S:A", "S:B", "L:B"), source.calls)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(5, store.paths("r").size)
    }

    @Test
    fun aSliceAndItsOneLevelRetryBothTimingOutSkipOnlyThatFolder() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, timeoutSlices = setOf("B"), timeoutLevels = true)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "S:A", "S:B", "L:B"), source.calls)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "root.mkv"), store.paths("r"))
        assertEquals(1, result.failedFolders)
        // A timeout may pass: the folder is due again at the next recheck.
        assertEquals(listOf(Triple("B", RcloneIndexWarnings.RETRY_LATER, true)), store.recorded)
    }

    @Test
    fun aForbiddenFolderIsSkippedWithAWarningAndTheRunCompletes() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, failPaths = mapOf("A" to "googleapi: Error 403: The user does not have permission"), failStatus = 403)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        // The slice fails, the one-level retry fails too, B is untouched.
        assertEquals(listOf("L:", "S:A", "L:A", "S:B"), source.calls)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(listOf("B/b1.mkv", "root.mkv"), store.paths("r"))
        assertEquals(1, result.failedFolders)
        assertEquals(listOf(Triple("A", RcloneIndexWarnings.UNREADABLE, false)), store.recorded)
    }

    @Test
    fun aSkippedFolderKeepsItsOldRows() = runTest {
        val store = MemoryIndexStore()
        RcloneIndexer(store, FakeIndexSource(tree)) { 1L }.run("r")
        val denied = FakeIndexSource(tree, failPaths = mapOf("A" to "permission denied"))
        RcloneIndexer(store, denied) { 2L }.run("r")
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
    }

    @Test
    fun aBadFolderInsideASliceDoesNotCostTheSiblingsTheirListing() = runTest {
        val store = MemoryIndexStore()
        // The slice of A fails because of A/S; one level of A works and A/S is then skipped on its own.
        val source = FakeIndexSource(tree, failPaths = mapOf("A/S" to "permission denied"))
        val inner = object : RcloneIndexSource {
            override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
                if (path == "A" && recursive) throw RcloneRpcException("operations/list", 403, "permission denied")
                return source.list(remote, path, recursive)
            }
        }
        val result = RcloneIndexer(store, inner) { 5L }.run("r")
        assertEquals(listOf("A/a1.mkv", "A/a2.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
        assertEquals(1, result.failedFolders)
        assertEquals(listOf("A/S"), store.recorded.map { it.first })
    }

    @Test
    fun theRootFailingStillAbortsTheRun() = runTest {
        val denied = FakeIndexSource(tree, failPaths = mapOf("" to "permission denied"))
        assertFailsWith<RcloneRpcException> { RcloneIndexer(MemoryIndexStore(), denied) { 5L }.run("r") }
        val timeout = FakeIndexSource(tree, timeoutSlices = setOf(""), timeoutLevels = true)
        assertFailsWith<RcloneTimeoutException> { RcloneIndexer(MemoryIndexStore(), timeout) { 5L }.run("r") }
        assertEquals(listOf("L:"), timeout.calls)
    }

    @Test
    fun aDeadSignInOrNoNetworkAbortsInsteadOfSkippingEveryFolder() = runTest {
        for (text in listOf("401 Unauthorized", "oauth2: invalid_grant", "dial tcp: lookup api.dropbox.com: no such host")) {
            val store = MemoryIndexStore()
            val source = FakeIndexSource(tree, failPaths = mapOf("B" to text))
            assertFailsWith<RcloneRpcException> { RcloneIndexer(store, source) { 5L }.run("r") }
            assertEquals(IndexRunState.Running, store.status("r").state)
            assertTrue(store.recorded.isEmpty())
        }
    }

    @Test
    fun manyTimeoutsInARowLookLikeADeadRemoteAndEndTheRun() = runTest {
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 9).map { "F$it/" }
        for (i in 0 until 9) big["F$i"] = listOf("f.mkv")
        val store = MemoryIndexStore()
        val everyFolder = (0 until 9).map { "F$it" }.toSet()
        val source = FakeIndexSource(big, timeoutSlices = everyFolder, timeoutLevels = true)
        assertFailsWith<RcloneTimeoutException> { RcloneIndexer(store, source) { 5L }.run("r") }
        assertEquals(RcloneIndexer.MAX_CONSECUTIVE_RETRYABLE, store.recorded.size)
        assertEquals(IndexRunState.Running, store.status("r").state)
    }

    @Test
    fun aListingThatWorksBreaksTheStreakOfTimeouts() = runTest {
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 12).map { "F$it/" }
        for (i in 0 until 12) big["F$i"] = listOf("f.mkv")
        // Every third folder times out: never five in a row.
        val slow = (0 until 12 step 3).map { "F$it" }.toSet()
        val store = MemoryIndexStore()
        val source = FakeIndexSource(big, timeoutSlices = slow, timeoutLevels = true)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(4, result.failedFolders)
        assertEquals(IndexRunState.Idle, store.status("r").state)
    }

    @Test
    fun onlyRclonesDirectoryNotFoundEmptiesAFolder() = runTest {
        // fs.ErrorDirNotFound text (fs/fs.go:36): the folder is gone, its rows go.
        val gone = MemoryIndexStore()
        RcloneIndexer(gone, FakeIndexSource(tree)) { 1L }.run("r")
        RcloneIndexer(gone, FakeIndexSource(tree, failPaths = mapOf("B" to "directory not found"))) { 2L }.run("r")
        assertEquals(listOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "root.mkv"), gone.paths("r"))
        // The same through HTTP 404, rc's status for it (fs/rc/params.go:316).
        val http = MemoryIndexStore()
        RcloneIndexer(http, FakeIndexSource(tree)) { 1L }.run("r")
        RcloneIndexer(http, FakeIndexSource(tree, failPaths = mapOf("B" to "gone"), failStatus = 404)) { 2L }.run("r")
        assertEquals(4, http.paths("r").size)
        // Any other "not found" keeps the rows and is a warning.
        for (text in listOf("path/not_found/", "couldn't find folder: not found", "something not found upstream")) {
            val kept = MemoryIndexStore()
            RcloneIndexer(kept, FakeIndexSource(tree)) { 1L }.run("r")
            RcloneIndexer(kept, FakeIndexSource(tree, failPaths = mapOf("B" to text))) { 2L }.run("r")
            assertEquals(5, kept.paths("r").size, text)
            assertEquals(listOf("B"), kept.recorded.map { it.first })
        }
    }

    @Test
    fun foldersAreListedFourAtATimeAndEveryOneIsCommitted() = runTest {
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 20).map { "F$it/" }
        for (i in 0 until 20) big["F$i"] = listOf("f$i.mkv")
        var active = 0
        var peak = 0
        val source = FakeIndexSource(big, onCall = { path ->
            if (path.isNotEmpty()) {
                active++
                peak = maxOf(peak, active)
                delay(10)
                active--
            }
        })
        val store = MemoryIndexStore()
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(4, peak)
        assertEquals(20, store.paths("r").size)
        assertEquals(21, result.folders)
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertEquals(20, store.status("r").files)
    }

    @Test
    fun concurrencyOfOneListsOneFolderAtATime() = runTest {
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 6).map { "F$it/" }
        for (i in 0 until 6) big["F$i"] = listOf("f.mkv")
        var active = 0
        var peak = 0
        val source = FakeIndexSource(big, onCall = { path ->
            if (path.isNotEmpty()) {
                active++
                peak = maxOf(peak, active)
                delay(10)
                active--
            }
        })
        val indexer = RcloneIndexer(MemoryIndexStore(), source) { 5L }
        indexer.concurrency = 1
        indexer.run("r")
        assertEquals(1, peak)
    }

    @Test
    fun aCancelledRunLeavesOnlyUncommittedFoldersQueued() = runTest {
        val big = HashMap<String, List<String>>()
        big[""] = (0 until 8).map { "F$it/" }
        for (i in 0 until 8) big["F$i"] = listOf("f$i.mkv")
        val store = MemoryIndexStore()
        val source = FakeIndexSource(big, onCall = { path -> if (path == "F5") throw kotlinx.coroutines.CancellationException("stop") })
        assertFailsWith<kotlinx.coroutines.CancellationException> { RcloneIndexer(store, source) { 5L }.run("r") }
        assertEquals(IndexRunState.Running, store.status("r").state)
        // Resuming lists what is still queued and ends with all eight folders.
        val again = FakeIndexSource(big)
        RcloneIndexer(store, again) { 6L }.run("r")
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertTrue(again.calls.size < 8, "committed folders are not listed again: ${again.calls}")
        assertEquals(8, store.paths("r").size)
    }

    @Test
    fun aFolderCoveredByAnotherRemoteIsNotListed() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree)
        val indexer = RcloneIndexer(store, source) { 5L }
        indexer.covered = { listOf("A") }
        indexer.run("r")
        assertEquals(listOf("L:", "S:B"), source.calls)
        assertEquals(listOf("B/b1.mkv", "root.mkv"), store.paths("r"))
    }

    @Test
    fun aRemoteCoveredAsAWholeListsNothingAndIsNotFlaggedEmpty() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree)
        val indexer = RcloneIndexer(store, source) { 5L }
        indexer.covered = { listOf("") }
        val result = indexer.run("r")
        assertTrue(store.paths("r").isEmpty())
        assertEquals(IndexRunState.Idle, store.status("r").state)
        assertTrue(result.completed)
        assertFalse(result.rootEmpty)
    }
}

class RcloneUpstreamsTest {
    private val config = """
        [pb-drop]
        type = dropbox

        [gd]
        type = drive

        [Nuvio]
        type = combine
        upstreams = movies=pb-drop:Movies "my shows=gd:TV Shows" misc=other:x

        [view]
        type = alias
        remote = pb-drop:Movies

        [merged]
        type = union
        upstreams = pb-drop:a gd:b:ro

        [partial]
        type = union
        upstreams = pb-drop:a nope:b
    """.trimIndent()

    @Test
    fun aCombineDirIsCoveredWhenItsUpstreamIsActive() {
        assertEquals(listOf("movies", "my shows"), RcloneUpstreams.covered(config, "Nuvio", listOf("Nuvio", "pb-drop", "gd")))
        assertEquals(listOf("movies"), RcloneUpstreams.covered(config, "Nuvio", listOf("Nuvio", "pb-drop")))
        assertTrue(RcloneUpstreams.covered(config, "Nuvio", listOf("Nuvio")).isEmpty())
    }

    @Test
    fun anUpstreamThatIsNotActiveIsNotCoveredAndARemoteDoesNotCoverItself() {
        assertTrue(RcloneUpstreams.covered(config, "Nuvio", listOf("misc")).isEmpty())
        assertTrue(RcloneUpstreams.covered(config, "pb-drop", listOf("pb-drop", "gd")).isEmpty())
    }

    @Test
    fun anAliasOrUnionIsCoveredAsAWholeOnlyWhenAllItsUpstreamsAre() {
        assertEquals(listOf(""), RcloneUpstreams.covered(config, "view", listOf("pb-drop")))
        assertTrue(RcloneUpstreams.covered(config, "view", listOf("gd")).isEmpty())
        assertEquals(listOf(""), RcloneUpstreams.covered(config, "merged", listOf("pb-drop", "gd")))
        assertTrue(RcloneUpstreams.covered(config, "merged", listOf("pb-drop")).isEmpty())
        assertTrue(RcloneUpstreams.covered(config, "partial", listOf("pb-drop", "gd")).isEmpty())
    }

    @Test
    fun aMissingRemoteOrAnotherTypeCoversNothing() {
        assertTrue(RcloneUpstreams.covered(config, "ghost", listOf("pb-drop")).isEmpty())
        assertTrue(RcloneUpstreams.covered(config, "gd", listOf("pb-drop")).isEmpty())
    }
}

/** A store whose [fresh] folders were just filled by a live listing (write-through). */
private class FreshStore(private val fresh: Set<String>) : MemoryIndexStore() {
    override fun folderFresh(remote: String, folder: String, nowMs: Long, maxAgeMs: Long) = folder in fresh

    override fun childFolders(remote: String, folder: String, offset: Int, limit: Int): List<String> =
        if (folder == "A") listOf("S") else emptyList()
}

class RcloneIndexMirrorTest {
    private val tree = mapOf(
        "" to listOf("root.mkv", "A/", "B/"),
        "A" to listOf("a1.mkv", "a2.mkv", "S/", "a.nfo"),
        "A/S" to listOf("deep.mkv", "empty/"),
        "B" to listOf("b1.mkv"),
    )

    // ---- A: a run that left folders out is not complete

    @Test
    fun aCleanRunIsCompleteAndReportsItsFilesByKind() = runTest {
        val store = MemoryIndexStore()
        val result = RcloneIndexer(store, FakeIndexSource(tree)) { 5L }.run("r")
        assertTrue(result.complete)
        assertEquals(true, store.lastFinishComplete)
        assertEquals(5L, store.status("r").lastCompleteMs)
        assertEquals(0L, store.status("r").leftFolders)
        assertEquals(5, result.videoFiles)
        assertEquals(1, result.otherFiles)
        assertEquals(0, result.subtitleFiles)
        assertTrue(result.summary().startsWith("complete"))
    }

    @Test
    fun anOversizeFolderMakesTheRunIncompleteInsteadOfFinishingItAsComplete() = runTest {
        // The device case: a folder with over a thousand sub-folders is too big in one answer and one level, so it is
        // skipped. The old run still ended as complete (RcloneIndexer.run: warned++ then store.finish), the index looked
        // done, and the browse view showed what little was there. Now the run says what it left out.
        val big = HashMap<String, List<String>>()
        big[""] = listOf("Index/")
        big["Index"] = listOf("Movies/")
        big["Index/Movies"] = listOf("A/", "B/")
        big["Index/Movies/A"] = (0 until 30).map { "F$it/" }
        for (i in 0 until 30) big["Index/Movies/A/F$i"] = listOf("m$i.mkv")
        big["Index/Movies/B"] = listOf("b.mkv")
        val store = MemoryIndexStore()
        val result = RcloneIndexer(store, FakeIndexSource(big, oversize = setOf("Index/Movies/A"))) { 5L }.run("r")
        assertFalse(result.complete)
        assertFalse(result.completed)
        assertEquals(1, result.oversizeFolders)
        assertEquals(false, store.lastFinishComplete)
        assertEquals(0L, store.status("r").lastCompleteMs)
        assertEquals(1L, store.status("r").leftFolders)
        assertEquals(listOf("Index/Movies/B/b.mkv"), store.paths("r"))
        assertTrue(result.summary().startsWith("INCOMPLETE"))
        assertTrue("1 skipped (too large)" in result.summary())
    }

    @Test
    fun timeoutsAndErrorsMakeItIncompleteAndAreCountedByReason() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, timeoutSlices = setOf("B"), timeoutLevels = true, failPaths = mapOf("A" to "permission denied"))
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertFalse(result.complete)
        assertEquals(1, result.errorFolders)
        assertEquals(1, result.timeoutFolders)
        assertEquals(2L, store.status("r").leftFolders)
        assertTrue("1 skipped (error)" in result.summary() && "1 skipped (timeout)" in result.summary())
    }

    @Test
    fun aLaterRunThatListsTheSkippedFolderCompletesTheIndex() = runTest {
        val store = MemoryIndexStore()
        RcloneIndexer(store, FakeIndexSource(tree, timeoutSlices = setOf("B"), timeoutLevels = true)) { 5L }.run("r")
        assertEquals(1L, store.status("r").leftFolders)
        val result = RcloneIndexer(store, FakeIndexSource(tree)) { 9L }.run("r")
        assertTrue(result.complete)
        assertEquals(0L, store.status("r").leftFolders)
        assertEquals(9L, store.status("r").lastCompleteMs)
    }

    @Test
    fun anIncompleteIndexIsDueAgainAfterAShortWaitNotADay() {
        val now = 100 * DAY
        val left = IndexStatus(IndexRunState.Idle, 1, now - 2 * 3_600_000L, 10, 0, leftFolders = 3, lastFinishMs = now - 29 * 60_000L)
        assertFalse(RcloneIndexPolicy.isDue(left, now))
        val later = IndexStatus(IndexRunState.Idle, 1, now - 2 * 3_600_000L, 10, 0, leftFolders = 3, lastFinishMs = now - 31 * 60_000L)
        assertTrue(RcloneIndexPolicy.isDue(later, now))
        val done = IndexStatus(IndexRunState.Idle, 1, now - 2 * 3_600_000L, 10, 0, leftFolders = 0, lastFinishMs = now - 31 * 60_000L)
        assertFalse(RcloneIndexPolicy.isDue(done, now))
    }

    @Test
    fun skipReasonsMapFromTheWarningCodes() {
        assertEquals(RcloneFolderState.REASON_OVERSIZE, RcloneFolderState.reason(99_000_000))
        assertEquals(RcloneFolderState.REASON_ERROR, RcloneFolderState.reason(RcloneIndexWarnings.UNREADABLE))
        assertEquals(RcloneFolderState.REASON_TIMEOUT, RcloneFolderState.reason(RcloneIndexWarnings.RETRY_LATER))
    }

    // ---- B: every file and every folder

    @Test
    fun everyFileKindAndEveryFolderIsStoredEvenWithoutVideos() = runTest {
        val store = MemoryIndexStore()
        RcloneIndexer(store, FakeIndexSource(tree)) { 5L }.run("r")
        assertTrue("A/a.nfo" in store.paths("r"))
        assertEquals(INDEX_KIND_OTHER, store.files["r\u0000A/a.nfo"]!!.entry.kind)
        // A folder with no file at all is listed OK, and the cut folders of a slice get their own task and listing.
        assertTrue("A/S/empty" in store.listedPaths)
        assertEquals(setOf("", "A", "A/S", "B", "A/S/empty"), store.listedPaths)
        assertEquals(0L, store.status("r").leftFolders)
    }

    // ---- D / F: per-folder state and write-through

    @Test
    fun aFolderAWriteThroughJustFilledIsNotListedAgainAndItsChildrenGoOn() = runTest {
        val store = FreshStore(setOf("A"))
        val source = FakeIndexSource(tree)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(1, result.freshFolders)
        // A itself was not asked; its child folder (from the index) was.
        assertTrue("S:A" !in source.calls && "L:A" !in source.calls)
        assertTrue("S:A/S" in source.calls)
        assertTrue(result.complete)
    }

    // ---- ListR strategy

    @Test
    fun aListRBackendListsEachTopLevelFolderAsOneSubtree() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, listR = true)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "T:A", "T:B"), source.calls)
        assertEquals(setOf("A/S/deep.mkv", "A/a1.mkv", "A/a2.mkv", "A/a.nfo", "B/b1.mkv", "root.mkv"), store.paths("r").toSet())
        assertEquals(setOf("", "A", "A/S", "A/S/empty", "B"), store.listedPaths)
        assertTrue(result.complete)
    }

    @Test
    fun aSubtreeThatIsTooBigOrFailsIsSplitIntoItsChildren() = runTest {
        for (source in listOf(
            FakeIndexSource(tree, listR = true, subtreeOversize = setOf("A")),
            FakeIndexSource(tree, listR = true, subtreeTimeouts = setOf("A")),
        )) {
            val store = MemoryIndexStore()
            val result = RcloneIndexer(store, source) { 5L }.run("r")
            // A is listed one level instead; its folder S then goes on as a subtree of its own.
            assertEquals(listOf("L:", "T:A", "L:A", "T:B", "T:A/S"), source.calls)
            assertEquals(6, store.paths("r").size)
            assertTrue(result.complete)
        }
    }

    @Test
    fun aBackendWithoutListRKeepsTheSlicedWalk() = runTest {
        val source = FakeIndexSource(tree, listR = false)
        RcloneIndexer(MemoryIndexStore(), source) { 5L }.run("r")
        assertEquals(listOf("L:", "S:A", "S:B", "S:A/S/empty"), source.calls)
    }

    @Test
    fun aForbiddenSubtreeFallsBackToItsLevelAndIsThenSkipped() = runTest {
        val store = MemoryIndexStore()
        val source = FakeIndexSource(tree, listR = true, failPaths = mapOf("A" to "permission denied"))
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "T:A", "L:A", "T:B"), source.calls)
        assertFalse(result.complete)
        assertEquals(1, result.errorFolders)
    }
}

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

    override fun nextTasks(remote: String, run: Long, limit: Int): List<CrawlTask> =
        tasks.filter { it.first !in done }.take(limit).map { CrawlTask(it.first, it.second, it.third) }

    /** Warnings as recorded: path, code or chars, retryLater. */
    val recorded = ArrayList<Triple<String, Long, Boolean>>()

    override fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long, retryLater: Boolean) {
        recorded += Triple(path, chars, retryLater)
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
) : RcloneIndexSource {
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
        val entries = ArrayList<IndexEntry>()
        val folders = ArrayList<String>()
        var raw = 0
        val depth = if (recursive) RcloneIndexListing.SLICE_DEPTH else 1
        fun walk(folder: String, level: Int) {
            for (child in tree[folder].orEmpty()) {
                raw++
                if (child.endsWith("/")) {
                    val sub = RclonePaths.join(folder, child.removeSuffix("/"))
                    if (level == depth) folders += sub else walk(sub, level + 1)
                } else {
                    entries += video(RclonePaths.join(folder, child))
                }
            }
        }
        walk(path, 1)
        if (path in wide) raw = RcloneIndexListing.WIDE_PAGE + 1
        biggestPage = maxOf(biggestPage, raw)
        return IndexPage(entries, folders, raw)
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
        assertEquals(listOf("L:", "S:A", "S:B", "L:A"), source.calls)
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

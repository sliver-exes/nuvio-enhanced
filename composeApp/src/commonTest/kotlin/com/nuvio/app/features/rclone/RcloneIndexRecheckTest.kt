package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private const val D = RcloneFolderPolicy.DAY_MS

class RcloneFolderPolicyTest {
    @Test
    fun recentFoldersAreDueDailyOldOnesWeekly() {
        val now = 100 * D
        // Changed 10 days ago: daily.
        assertFalse(RcloneFolderPolicy.isDue(checkedMs = now - D + 1, changedMs = now - 10 * D, nowMs = now))
        assertTrue(RcloneFolderPolicy.isDue(checkedMs = now - D, changedMs = now - 10 * D, nowMs = now))
        // Changed 60 days ago: weekly.
        assertFalse(RcloneFolderPolicy.isDue(checkedMs = now - 6 * D, changedMs = now - 60 * D, nowMs = now))
        assertTrue(RcloneFolderPolicy.isDue(checkedMs = now - 7 * D, changedMs = now - 60 * D, nowMs = now))
    }

    @Test
    fun aSkippedFolderThatMayPassBacksOffByAttemptCountUpToAWeek() {
        val half = RcloneFolderPolicy.RETRY_BASE_MS
        val timeout = RcloneFolderState.REASON_TIMEOUT
        assertEquals(half, RcloneFolderPolicy.retryAfterMs(timeout, 1))
        assertEquals(2 * half, RcloneFolderPolicy.retryAfterMs(timeout, 2))
        assertEquals(4 * half, RcloneFolderPolicy.retryAfterMs(timeout, 3))
        assertEquals(8 * half, RcloneFolderPolicy.retryAfterMs(timeout, 4))
        // Never below the first wait, never past a week, however many tries.
        assertEquals(half, RcloneFolderPolicy.retryAfterMs(timeout, 0))
        assertEquals(256 * half, RcloneFolderPolicy.retryAfterMs(timeout, 9))
        assertEquals(7 * D, RcloneFolderPolicy.retryAfterMs(timeout, 10))
        assertEquals(7 * D, RcloneFolderPolicy.retryAfterMs(timeout, 500))
    }

    @Test
    fun aFolderThatCannotBeReadForGoodOrIsTooLargeIsTriedWeekly() {
        for (attempts in listOf(1L, 2L, 30L)) {
            assertEquals(7 * D, RcloneFolderPolicy.retryAfterMs(RcloneFolderState.REASON_ERROR, attempts))
            assertEquals(7 * D, RcloneFolderPolicy.retryAfterMs(RcloneFolderState.REASON_OVERSIZE, attempts))
        }
    }

    @Test
    fun theThirtyDayEdge() {
        val now = 100 * D
        assertEquals(D, RcloneFolderPolicy.intervalMs(changedMs = now - 30 * D + 1, nowMs = now))
        assertEquals(7 * D, RcloneFolderPolicy.intervalMs(changedMs = now - 30 * D, nowMs = now))
    }
}

class RcloneIndexSettingsTest {
    @Test
    fun defaultsAreAnyConnectionAndNotOnlyWhileCharging() {
        val settings = RcloneIndexSettings.parse(null)
        assertFalse(settings.wifiOnly)
        assertFalse(settings.onlyWhileCharging)
        assertEquals(settings, RcloneIndexSettings.parse("not json"))
        assertEquals(settings, RcloneIndexSettings.parse("{}"))
    }

    @Test
    fun roundTripsAndIgnoresUnknownKeys() {
        val set = RcloneIndexSettings(wifiOnly = true, onlyWhileCharging = true)
        assertEquals(set, RcloneIndexSettings.parse(RcloneIndexSettings.encode(set)))
        assertEquals(RcloneIndexSettings(wifiOnly = true), RcloneIndexSettings.parse("""{"wifiOnly":true,"later":1}"""))
    }
}

/** A store that answers the recheck questions from a set, and records what the indexer told it. */
private class RecheckStore(private val quiet: Set<String>) : MemoryIndexStore() {
    val skipped = ArrayList<String>()
    val warned = ArrayList<String>()

    override fun subtreeDue(remote: String, path: String, nowMs: Long) = path !in quiet

    override fun skip(remote: String, run: Long, task: CrawlTask, path: String) {
        skipped += path
        // Closes the task the way the real store does.
        commit(remote, run, task, emptyList(), emptyList())
    }

    override fun recordWarning(remote: String, path: String, chars: Long, nowMs: Long) {
        warned += path
    }
}

class RcloneIndexerRecheckTest {
    private val tree = mapOf(
        "" to listOf("root.mkv", "A/", "B/"),
        "A" to listOf("a1.mkv"),
        "B" to listOf("b1.mkv"),
    )

    @Test
    fun aRecheckLeavesQuietSubtreesAlone() = runTest {
        val store = RecheckStore(quiet = setOf("B"))
        val source = FakeIndexSource(tree)
        val result = RcloneIndexer(store, source) { 5L }.run("r", full = false)
        assertEquals(listOf("L:", "S:A"), source.calls)
        assertEquals(listOf("B"), store.skipped)
        assertEquals(1, result.skippedSubtrees)
    }

    @Test
    fun indexNowListsEverythingEvenWhenNothingIsDue() = runTest {
        val store = RecheckStore(quiet = setOf("", "A", "B"))
        val source = FakeIndexSource(tree)
        RcloneIndexer(store, source) { 5L }.run("r", full = true)
        assertEquals(listOf("L:", "S:A", "S:B"), source.calls)
        assertTrue(store.skipped.isEmpty())
    }

    @Test
    fun anOversizeSliceFallsBackToOneLevelThenIsSkippedAndWarned() = runTest {
        val store = RecheckStore(quiet = emptySet())
        // A's slice is too big but its single level fits; B is too big even as one level.
        val source = FakeIndexSource(tree, oversize = setOf("A", "B"), oversizeSlices = false)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "S:A", "L:A", "S:B", "L:B"), source.calls)
        assertEquals(listOf("A", "B"), store.warned)
        assertEquals(2, result.oversizeFolders)
        assertEquals(listOf("root.mkv"), store.paths("r"))
    }

    @Test
    fun aSliceThatOnlyFailsAsASliceStillIndexesLevelByLevel() = runTest {
        val store = RecheckStore(quiet = emptySet())
        val source = FakeIndexSource(tree, oversize = setOf("A"), oversizeSlices = true)
        val result = RcloneIndexer(store, source) { 5L }.run("r")
        assertEquals(listOf("L:", "S:A", "L:A", "S:B"), source.calls)
        assertTrue(store.warned.isEmpty())
        assertEquals(0, result.oversizeFolders)
        assertEquals(listOf("A/a1.mkv", "B/b1.mkv", "root.mkv"), store.paths("r"))
    }
}

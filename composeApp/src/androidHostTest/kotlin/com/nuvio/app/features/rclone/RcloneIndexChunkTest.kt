package com.nuvio.app.features.rclone

import com.nuvio.app.features.rclone.sim.SimIndexStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before

/**
 * [RcloneIndexing.runChunk] with an in-memory store and a fake tree (no rclone, no SQLite): the gates, the budget and
 * the checkpoint. The tree is a root with six folders, each holding one video: seven list calls, six files.
 */
class RcloneIndexChunkTest {
    private val remote = "r"
    private val store = SimIndexStore()
    @Volatile
    private var conditions = IndexConditions()
    private val readBefore = RcloneIndexGate.read
    private val watchBefore = RcloneIndexing.chunkWatchMs

    private class TreeSource(private val latencyMs: Long, private val onCall: (Int) -> Unit = {}) : RcloneIndexSource {
        val calls = AtomicInteger()

        override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
            onCall(calls.incrementAndGet())
            delay(latencyMs)
            if (path.isEmpty()) {
                val folders = listOf("a", "b", "c", "d", "e", "f")
                return IndexPage(emptyList(), folders, rawCount = folders.size)
            }
            val entry = IndexEntry("$path/x.mkv", "x.mkv", 10, 0, INDEX_KIND_VIDEO)
            return IndexPage(listOf(entry), emptyList(), rawCount = 1)
        }
    }

    private fun lane() = IndexLane(
        now = { System.currentTimeMillis() },
        gate = { RcloneIndexGate.pauseReason() },
        minGapMs = 1,
        pageGapMs = 1,
        recheckMs = 20,
    )

    private fun use(source: TreeSource) {
        RcloneIndexing.sourceProvider = { SlowLaneSource(source, lane()) }
    }

    @Before
    fun setUp() {
        RcloneIndexGate.read = { conditions }
        RcloneIndexing.chunkWatchMs = 30
        RcloneIndexing.storeProvider = { store }
        RcloneIndexing.activeRemotes = { listOf(remote) }
        RcloneIndexing.afterRun = {}
    }

    @After
    fun tearDown() {
        RcloneIndexing.pauseQuiet()
        RcloneIndexGate.read = readBefore
        RcloneIndexing.chunkWatchMs = watchBefore
        RcloneIndexing.storeProvider = null
        RcloneIndexing.sourceProvider = { RcloneLibrary.indexSource() }
        RcloneIndexing.activeRemotes = { RcloneLibrary.activeRemotes.value }
        RcloneIndexing.afterRun = { RcloneRecent.onIndexRun() }
        RcloneIndexing.bookDaily = { RcloneIndexBackground.schedule(it) }
    }

    private class BrokenSource : RcloneIndexSource {
        val calls = AtomicInteger()

        override suspend fun list(remote: String, path: String, recursive: Boolean): IndexPage {
            calls.incrementAndGet()
            throw IllegalStateException("401 unauthorized")
        }
    }

    @Test
    fun aRemoteThatFailsThreeChunksIsLeftAloneUntilTheDailyRecheck() = runBlocking {
        val bad = "broken-remote"
        RcloneIndexing.activeRemotes = { listOf(bad) }
        val source = BrokenSource()
        RcloneIndexing.sourceProvider = { SlowLaneSource(source, lane()) }
        val outcomes = (1..3).map { RcloneIndexing.runChunk(listOf(bad), 5_000) }
        // Two retries are asked for; the third failure ends the chain quietly instead of asking for a fourth.
        assertEquals(listOf(ChunkOutcome.Failed, ChunkOutcome.Failed, ChunkOutcome.Done), outcomes)
        val callsAfterThree = source.calls.get()
        assertTrue(callsAfterThree >= 3, "each chunk tried the remote: $callsAfterThree")
        assertEquals(ChunkOutcome.Done, RcloneIndexing.runChunk(listOf(bad), 5_000))
        assertEquals(callsAfterThree, source.calls.get(), "a capped remote is not listed again")
    }

    @Test
    fun anOnRemoteGetsItsDailyWakeUpBeforeItsFirstSuccessAndAfterTheCap() = runBlocking {
        val bad = "never-worked"
        val booked = java.util.concurrent.CopyOnWriteArrayList<String>()
        RcloneIndexing.bookDaily = { booked += it }
        RcloneIndexing.activeRemotes = { listOf(bad) }
        RcloneIndexing.sourceProvider = { SlowLaneSource(BrokenSource(), lane()) }
        assertEquals(ChunkOutcome.Failed, RcloneIndexing.runChunk(listOf(bad), 5_000))
        assertTrue(bad in booked, "booked after a failed first chunk: $booked")
        booked.clear()
        repeat(2) { RcloneIndexing.runChunk(listOf(bad), 5_000) }
        booked.clear()
        // Capped now: the chunk ends quietly, and the remote still has its daily job.
        assertEquals(ChunkOutcome.Done, RcloneIndexing.runChunk(listOf(bad), 5_000))
        assertTrue(bad in booked, "booked while capped: $booked")
        // A remote that is not ON is not booked.
        booked.clear()
        RcloneIndexing.activeRemotes = { emptyList() }
        RcloneIndexing.runChunk(listOf("off"), 5_000)
        assertTrue(booked.isEmpty(), "an OFF remote is not booked: $booked")
    }

    @Test
    fun aHotDeviceHoldsTheChunkBeforeAnyCall() = runBlocking {
        val source = TreeSource(latencyMs = 10)
        use(source)
        conditions = IndexConditions(thermalHot = true)
        assertEquals(ChunkOutcome.Paused, RcloneIndexing.runChunk(listOf(remote), 5_000))
        assertEquals(0, source.calls.get())
        assertEquals(IndexRunState.None, store.status(remote).state)
    }

    @Test
    fun batterySaverAndAPlayingVideoHoldTheChunkToo() = runBlocking {
        val source = TreeSource(latencyMs = 10)
        use(source)
        conditions = IndexConditions(batterySaver = true)
        assertEquals(ChunkOutcome.Paused, RcloneIndexing.runChunk(listOf(remote), 5_000))
        conditions = IndexConditions(playing = true)
        assertEquals(ChunkOutcome.Paused, RcloneIndexing.runChunk(listOf(remote), 5_000))
        assertEquals(0, source.calls.get())
    }

    @Test
    fun aChunkThatOutlastsItsBudgetStopsAtACheckpointAndLaterChunksFinishTheIndex() = runBlocking {
        val source = TreeSource(latencyMs = 150)
        use(source)
        val outcomes = mutableListOf<ChunkOutcome>()
        outcomes += RcloneIndexing.runChunk(listOf(remote), 400)
        assertEquals(ChunkOutcome.More, outcomes.single())
        delay(100) // the cut-off call ends at its next suspension point
        assertEquals(IndexRunState.Running, store.status(remote).state, "the checkpoint keeps the run open")
        assertTrue(store.paths(remote).size < 6, "not finished yet: ${store.paths(remote).size} files committed")
        var guard = 0
        while (outcomes.last() == ChunkOutcome.More && guard++ < 20) outcomes += RcloneIndexing.runChunk(listOf(remote), 400)
        assertEquals(ChunkOutcome.Done, outcomes.last(), "outcomes $outcomes")
        assertTrue(outcomes.count { it == ChunkOutcome.More } >= 1)
        val done = store.status(remote)
        assertEquals(IndexRunState.Idle, done.state)
        assertEquals(6L, done.files)
        assertEquals(6, store.paths(remote).size)
        // A cut-off call is made again, a finished one never: at most one repeat per interruption.
        assertTrue(source.calls.get() <= 7 + outcomes.size, "calls ${source.calls.get()} over ${outcomes.size} chunks")
    }

    @Test
    fun theDeviceTurningHotMidRunPausesTheChunkAndNothingMoreIsListed() = runBlocking {
        val source = TreeSource(latencyMs = 100, onCall = { n -> if (n == 3) conditions = IndexConditions(thermalHot = true) })
        use(source)
        assertEquals(ChunkOutcome.Paused, RcloneIndexing.runChunk(listOf(remote), 10_000))
        val atPause = source.calls.get()
        delay(400)
        assertEquals(atPause, source.calls.get(), "no call starts while the device is hot")
        assertEquals(IndexRunState.Running, store.status(remote).state)
        conditions = IndexConditions()
        assertEquals(ChunkOutcome.Done, RcloneIndexing.runChunk(listOf(remote), 10_000))
        assertEquals(6L, store.status(remote).files)
    }

    @Test
    fun aRunTheAppIsAlreadyMakingIsNotCutShortByAChunk() = runBlocking {
        val source = TreeSource(latencyMs = 100)
        use(source)
        RcloneIndexing.start(listOf(remote))
        assertEquals(ChunkOutcome.More, RcloneIndexing.runChunk(listOf(remote), 100))
        withTimeout(15_000) { RcloneIndexing.state.first { !it.busy } }
        val status = store.status(remote)
        assertEquals(IndexRunState.Idle, status.state)
        assertEquals(6L, status.files)
    }
}

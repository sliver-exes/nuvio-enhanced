package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * An [RcloneEngine] that forwards to the real rcd and records every rc call: when it started, and how many rclone jobs
 * are open at once (an `_async` operations/list opens one, a finished job/status or a job/stop closes it).
 */
internal class CountingEngine(private val inner: RcloneEngine) : RcloneEngine {
    class Call(val method: String, val atMs: Long)

    val calls = CopyOnWriteArrayList<Call>()
    private val open: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val peak = AtomicInteger()

    /** The most list jobs that were open in rclone at the same moment. */
    val peakOpenJobs: Int get() = peak.get()

    override fun initialize(configPath: String, tpsLimit: Double): String? = inner.initialize(configPath, tpsLimit)

    override fun call(method: String, input: String): RcloneEngineResult {
        calls += Call(method, System.nanoTime() / 1_000_000)
        val result = inner.call(method, input)
        if (result.status != 200) return result
        when (method) {
            RcloneRpcPolicy.LIST -> {
                val id = runCatching { Json.parseToJsonElement(result.output).jsonObject["jobid"]?.jsonPrimitive?.longOrNull }.getOrNull()
                if (id != null) {
                    open += id
                    peak.accumulateAndGet(open.size) { a, b -> maxOf(a, b) }
                }
            }
            "job/status" -> {
                val finished = runCatching { Json.parseToJsonElement(result.output).jsonObject["finished"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
                if (finished == true) jobId(input)?.let { open -= it }
            }
            "job/stop" -> jobId(input)?.let { open -= it }
        }
        return result
    }

    private fun jobId(input: String): Long? =
        runCatching { Json.parseToJsonElement(input).jsonObject["jobid"]?.jsonPrimitive?.longOrNull }.getOrNull()

    /** Start times of the calls that touch the remote's backend (list, stat, fsinfo): the ones the tpslimit counts. */
    fun backendStarts(): List<Long> =
        calls.filter { it.method == RcloneRpcPolicy.LIST || it.method == RcloneRpcPolicy.STAT || it.method == RcloneRpcPolicy.FSINFO }
            .map { it.atMs }.sorted()

    /** The most calls of [methods] that start inside any one window of [windowMs]. */
    fun busiestWindow(starts: List<Long>, windowMs: Long = 1000): Int =
        starts.indices.maxOfOrNull { i -> starts.count { it >= starts[i] && it < starts[i] + windowMs } } ?: 0
}

/** What a real index run through the quiet path leaves behind. */
internal class QuietRun(
    val outcomes: List<ChunkOutcome>,
    val store: SimIndexStore,
    val engine: CountingEngine,
    val lane: IndexLane,
)

internal object QuietSim {
    const val REMOTE = "sim-plain"

    /** Short on purpose: the index of the fixture takes about ten pages at one a second, so it needs several chunks. */
    const val CHUNK_BUDGET_MS = 2_000L

    /**
     * Wires the app's real [RcloneIndexing] to a real rcd (through [CountingEngine]) and an in-memory store, with the
     * production lane (two starts a second at most, a rest after each page), and runs [block].
     */
    fun <T> withRig(remote: String = REMOTE, block: suspend (store: SimIndexStore, engine: CountingEngine, lane: IndexLane) -> T): T = runBlocking {
        val engine = CountingEngine(SimEngine(SimEnv.url))
        val bridge = RcloneBridge(engine, RcloneBridge.DEFAULT_TPS_LIMIT)
        bridge.initialize(SimEnv.configPath)
        val store = SimIndexStore()
        val lane = IndexLane(now = { System.currentTimeMillis() })
        RcloneIndexing.storeProvider = { store }
        RcloneIndexing.sourceProvider = { SlowLaneSource(BridgeIndexSource(bridge, IndexLane.dispatcher), lane) }
        RcloneIndexing.activeRemotes = { listOf(remote) }
        RcloneIndexing.afterRun = {}
        val readBefore = RcloneIndexGate.read
        RcloneIndexGate.read = { IndexConditions() }
        try {
            block(store, engine, lane)
        } finally {
            RcloneIndexing.pauseQuiet()
            RcloneIndexGate.read = readBefore
            RcloneIndexing.storeProvider = null
            RcloneIndexing.sourceProvider = { RcloneLibrary.indexSource() }
            RcloneIndexing.activeRemotes = { RcloneLibrary.activeRemotes.value }
            RcloneIndexing.afterRun = { RcloneRecent.onIndexRun() }
        }
    }

    /** Chunks of [CHUNK_BUDGET_MS] until the index is done (at most 60 of them), through [step]. */
    suspend fun chunks(step: suspend () -> ChunkOutcome): List<ChunkOutcome> {
        val outcomes = mutableListOf<ChunkOutcome>()
        do {
            outcomes += step()
        } while (outcomes.last() == ChunkOutcome.More && outcomes.size < 60)
        return outcomes
    }
}

/**
 * The quiet index against a real rclone 1.76.0 (SIM): it completes across interrupted chunks, never has more than one
 * list job open, and starts at most two backend calls in any second. One run feeds all three checks.
 */
class RcloneIndexQuietSimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
    }

    private companion object {
        val run: QuietRun by lazy {
            QuietSim.withRig { store, engine, lane ->
                val outcomes = QuietSim.chunks { RcloneIndexing.runChunk(listOf(QuietSim.REMOTE), QuietSim.CHUNK_BUDGET_MS) }
                QuietRun(outcomes, store, engine, lane)
            }
        }
    }

    @Test
    fun q1_theIndexCompletesAcrossInterruptedChunksWithEveryFileAndFolder() {
        val oracle = SimFixtures.named("plain")
        val outcomes = run.outcomes
        assertEquals(ChunkOutcome.Done, outcomes.last(), "chunk outcomes $outcomes")
        assertTrue(outcomes.count { it == ChunkOutcome.More } >= 2, "interrupted chunks: $outcomes")
        val store = run.store
        assertEquals(IndexRunState.Idle, store.status(QuietSim.REMOTE).state)
        assertEquals(oracle.videos.size.toLong(), store.status(QuietSim.REMOTE).files, "video files in the status line")
        assertEquals(oracle.files, store.paths(QuietSim.REMOTE), "every file of sim-plain is in the index")
        assertEquals(oracle.dirs, store.listedFolders(QuietSim.REMOTE) - "", "every folder of sim-plain was listed")
        println("QUIET q1: ${outcomes.size} chunks (${outcomes.count { it == ChunkOutcome.More }} interrupted), ${store.paths(QuietSim.REMOTE).size} files")
    }

    @Test
    fun q2_atMostOneRcCallIsInFlight() {
        assertTrue(run.engine.peakOpenJobs >= 1, "the counter saw the list jobs")
        assertEquals(1, run.engine.peakOpenJobs, "list jobs open in rclone at once")
        assertEquals(1, run.lane.peakInFlight, "calls inside the lane at once")
        println("QUIET q2: peak open rclone jobs ${run.engine.peakOpenJobs}, peak in the lane ${run.lane.peakInFlight}, lane calls ${run.lane.callCount}")
    }

    @Test
    fun q3_theBackendRequestRateStaysAtOrBelowTwoPerSecond() {
        val starts = run.engine.backendStarts()
        assertTrue(starts.size >= 5, "enough calls to measure: ${starts.size}")
        val busiest = run.engine.busiestWindow(starts)
        assertTrue(busiest <= 2, "backend calls in the busiest second: $busiest")
        val all = run.engine.calls.map { it.atMs }.sorted()
        println("QUIET q3: ${starts.size} backend calls, busiest second $busiest; ${all.size} rc requests in all (job/status polls included), busiest second ${run.engine.busiestWindow(all)}")
    }
}

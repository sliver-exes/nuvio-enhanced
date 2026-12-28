package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The index of a big remote against a real rclone 1.76.0 and a real `rclone serve s3` (SIM): 50,000 files in 5,050
 * folders behind a backend that has ListR. The index finishes across chunks that cut it short, it asks the server for
 * about one page per thousand files and not one request per folder, and one rc call is in flight at a time.
 */
class RcloneIndexFastSimTest {
    private val remote = "sim-s3big"

    @Before
    fun needsS3() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
        Assume.assumeTrue("no s3 fixture in this simulation", SimEnv.s3Log != null)
    }

    private fun listRequests(): Int = SimEnv.s3Log!!.useLines { lines -> lines.count { "LIST BUCKET" in it } }

    @Test
    fun f1_aFiftyThousandFileRemoteIndexesInPagesNotInFolders() {
        val before = listRequests()
        val started = System.currentTimeMillis()
        QuietSim.withRig(remote, callDelayMs = 0) { store, engine, lane ->
            // 4 s chunks: a listing of one top folder takes well under that, so every chunk makes progress and the
            // call a chunk cuts off is made again by the next one.
            val outcomes = QuietSim.chunks { RcloneIndexing.runChunk(listOf(remote), 4_000L) }
            val wallMs = System.currentTimeMillis() - started
            val requests = listRequests() - before
            assertEquals(ChunkOutcome.Done, outcomes.last(), "chunk outcomes $outcomes")
            assertEquals(IndexRunState.Idle, store.status(remote).state)
            assertEquals(50_000, store.paths(remote).size, "every file of the remote is in the index")
            assertEquals(20_000L, store.status(remote).files, "video files in the status line")
            assertTrue(requests in 50..150, "s3 list requests $requests: about one page per 1000 files, not 5,050 folders")
            assertEquals(1, engine.peakOpenJobs, "list jobs open in rclone at once")
            assertEquals(1, lane.peakInFlight, "calls inside the lane at once")
            println("FAST f1: 50000 files, 5050 folders, ${outcomes.size} chunks (${outcomes.count { it == ChunkOutcome.More }} cut short), $requests s3 list requests, ${engine.calls.size} rc calls, $wallMs ms")
            SimEnv.reportFile?.appendText("FAST f1 ok | 50000 files in 5050 folders: $requests s3 list requests, ${outcomes.size} chunks, $wallMs ms\n")
        }
    }

    @Test
    fun f2_anInterruptionResumesFromTheSubtreeCheckpoint() {
        QuietSim.withRig(remote, callDelayMs = 0) { store, _, _ ->
            // A tiny budget cuts the run after the first subtree or two: the checkpoint holds what was committed.
            val first = RcloneIndexing.runChunk(listOf(remote), 2_500L)
            assertEquals(ChunkOutcome.More, first)
            val partial = store.paths(remote).size
            assertTrue(partial in 1 until 50_000, "a partial index is kept at the checkpoint: $partial files")
            assertEquals(IndexRunState.Running, store.status(remote).state)
            val outcomes = QuietSim.chunks { RcloneIndexing.runChunk(listOf(remote), 4_000L) }
            assertEquals(ChunkOutcome.Done, outcomes.last(), "outcomes $outcomes")
            assertEquals(50_000, store.paths(remote).size)
            println("FAST f2: cut after $partial files, finished in ${outcomes.size} more chunks")
        }
    }
}

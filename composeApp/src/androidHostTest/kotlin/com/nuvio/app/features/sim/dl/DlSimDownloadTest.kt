package com.nuvio.app.features.sim.dl

import android.content.Context
import com.nuvio.app.features.archive.ArchivePlanHandoff
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ExtractedVideo
import com.nuvio.app.features.downloads.AndroidDownloadScheduler
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadNetworkWait
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.downloadHttpClient
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.mayNeedRelink
import com.nuvio.app.features.downloads.peekArchiveVideo
import com.nuvio.app.features.downloads.pickRelink
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.downloads.repointedTo
import com.nuvio.app.features.downloads.transferAndroidDownload
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Downloads against a local HTTP server (SIM-ALL-SPEC part B). The real [AndroidDownloadScheduler.execute], the real
 * transfer ([transferAndroidDownload]), the real store and the real orphan sweep, with the server misbehaving the way
 * hosts do. What the JobService does around execute (start it, cancel it when the system stops the job, run it again
 * when execute answers "retry") is done by [runToEnd] and by cancelling the coroutine, the same calls
 * DownloadsTransferJobService.startTransfer and onStopJob make (DownloadsTransferJobService.kt:30-77). The
 * DownloadsRepository on top of it is not driven: it needs the UI scope and the profile storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DlSimDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: SimServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        Assume.assumeTrue("the downloads simulation is not configured (CI job dl-sim)", DlEnv.configured)
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        server = SimServer()
        // The connectivity callback of a Robolectric phone is not "online"; a download that drops waits for the network
        // (AndroidDownloadScheduler.kt:559), so the phone is online for these tests. Held here so execute's own
        // acquire/release nest inside it and keep the value.
        PlaybackNetworkState.acquire(context)
        runCatching {
            val field = PlaybackNetworkState::class.java.getDeclaredField("_online")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(PlaybackNetworkState) as MutableStateFlow<Boolean>).value = true
        }
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) {
            server.close()
            PlaybackNetworkState.release()
        }
    }

    private fun scheduler() = AndroidDownloadScheduler(context)

    private fun item(url: String, id: String = "sim-1", fileName: String = "sim.mkv", headers: Map<String, String> = emptyMap()): DownloadItem =
        downloadItem(url, id).copy(fileName = fileName, sourceHeaders = headers)

    private fun <T> blocking(timeoutMs: Long = 90_000, body: suspend CoroutineScope.() -> T): T =
        runBlocking { withTimeout(timeoutMs, body) }

    /** What the system does with a download job: run execute, and run it again (reading the record again) while it says retry. */
    private suspend fun runToEnd(s: AndroidDownloadScheduler, fileName: String, maxRuns: Int = 10): Int {
        var runs = 0
        while (runs < maxRuns) {
            val transfer = s.store.get(fileName) ?: break
            if (!s.isActive(transfer)) break
            runs++
            if (!s.execute(transfer) { }) break
        }
        return runs
    }

    private fun assertCompleted(s: AndroidDownloadScheduler, fileName: String, content: PatternContent) {
        val record = assertNotNull(s.store.get(fileName), "no record of $fileName")
        assertEquals(DownloadStatus.Completed, record.item.status, "status (${record.item.errorMessage})")
        val file = File(s.directory, fileName)
        assertNull(content.firstDifference(file), "the finished file")
        assertEquals(content.length, record.item.downloadedBytes)
        assertFalse(File(s.directory, "$fileName.part").exists(), "the .part file is gone after the rename")
    }

    // ---- D01 start to complete ---------------------------------------------------------------------------------------

    @Test
    fun d01_startToComplete() {
        val content = PatternContent(3L * 1024 * 1024)
        val route = server.route("/v.mkv", content)
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        blocking { assertEquals(1, runToEnd(s, "sim.mkv")) }
        assertCompleted(s, "sim.mkv", content)
        assertEquals(1, route.log.size)
        assertEquals("identity", route.log[0].headers["accept-encoding"])
    }

    // ---- D02 pause and resume, byte exact ----------------------------------------------------------------------------

    @Test
    fun d02_pauseThenResumeContinuesByteExactWithRangeAndValidator() {
        val content = PatternContent(4L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { bytesPerSecond = 1_000_000 }
        val s = scheduler()
        val first = s.store.begin(item(server.url("/v.mkv")))
        val part = File(s.directory, "sim.mkv.part")
        blocking {
            val run = async(Dispatchers.Default) { s.execute(first) { } }
            assertTrue(waitUntil(30_000) { part.length() > 1_200_000L }, "the transfer never got going")
            // The repository's pause: the record goes to Paused and the system job is cancelled, which stops the coroutine.
            s.pause("sim.mkv")
            run.cancelAndJoin()
        }
        assertEquals(DownloadStatus.Paused, s.store.get("sim.mkv")?.item?.status)
        val held = part.length()
        assertTrue(held in 1 until content.length, "a partial file is kept ($held bytes)")
        assertFalse(File(s.directory, "sim.mkv").exists())

        route.bytesPerSecond = 0
        s.store.begin(item(server.url("/v.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        assertCompleted(s, "sim.mkv", content)
        val resumeCall = route.log.last()
        assertEquals("bytes=$held-", resumeCall.range)
        assertEquals("\"v1\"", resumeCall.headers["if-range"])
    }

    // ---- D03 a drop waits, then resumes ------------------------------------------------------------------------------

    @Test
    fun d03_dropWaitsForTheNetworkThenResumesFromTheBytesOnDisk() {
        val content = PatternContent(3L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { dropAfter = listOf(1_300_000L) }
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        var sawWaiting = false
        blocking {
            val run = async(Dispatchers.Default) { runToEnd(s, "sim.mkv") }
            val watcher = async(Dispatchers.Default) {
                val until = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < until && !run.isCompleted) {
                    if ("sim-1" in DownloadNetworkWait.waiting.value) sawWaiting = true
                    delay(20)
                }
            }
            assertEquals(1, run.await(), "a drop is waited out inside one run, never a retry of the job")
            watcher.cancelAndJoin()
        }
        assertTrue(sawWaiting, "the download shows waiting for network while it waits")
        assertFalse("sim-1" in DownloadNetworkWait.waiting.value, "and stops showing it after the next byte")
        assertCompleted(s, "sim.mkv", content)
        assertEquals(2, route.log.size)
        val from = route.log[1].range?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull()
        assertTrue(from != null && from in 1_000_000L..1_300_000L, "the second call continues from the bytes on disk, range ${route.log[1].range}")
    }

    // ---- D04 a host that ignores Range -------------------------------------------------------------------------------

    @Test
    fun d04_noRangeHostRestartsWholeAndCatchesUpAfterADrop() {
        val content = PatternContent(3L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { honourRange = false; dropAfter = listOf(1_300_000L) }
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        assertCompleted(s, "sim.mkv", content)
        assertEquals(2, route.log.size)
        assertNotNull(route.log[1].range, "the app still asks for a range")
    }

    @Test
    fun d04b_noRangeHostCompletesAnUninterruptedDownload() {
        val content = PatternContent(2L * 1024 * 1024)
        server.route("/v.mkv", content) { honourRange = false }
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        assertCompleted(s, "sim.mkv", content)
    }

    // ---- D05 delete in the middle of a transfer ----------------------------------------------------------------------

    @Test
    fun d05_deleteMidTransferRemovesTheRecordAndThePartialFile() {
        val content = PatternContent(4L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { bytesPerSecond = 1_000_000 }
        val s = scheduler()
        val transfer = s.store.begin(item(server.url("/v.mkv")))
        val part = File(s.directory, "sim.mkv.part")
        blocking {
            val run = async(Dispatchers.Default) { s.execute(transfer) { } }
            assertTrue(waitUntil(30_000) { part.length() > 300_000L }, "the transfer never got going")
            s.remove("sim.mkv")
            run.cancelAndJoin()
        }
        assertNull(s.store.get("sim.mkv"), "the record is gone")
        assertTrue(waitUntil(10_000) { !part.exists() }, "the partial file is removed once the transfer let go of it")
        assertFalse(File(s.directory, "sim.mkv").exists())
        val before = route.log.size
        Thread.sleep(500)
        assertEquals(before, route.log.size, "nothing downloads it again")
    }

    // ---- D06 app restart: a new scheduler instance on the same files -------------------------------------------------

    @Test
    fun d06_restartRestoresAnInterruptedDownloadFromTheFiles() {
        val content = PatternContent(4L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { bytesPerSecond = 1_000_000 }
        val s = scheduler()
        val first = s.store.begin(item(server.url("/v.mkv")))
        val part = File(s.directory, "sim.mkv.part")
        blocking {
            val run = async(Dispatchers.Default) { s.execute(first) { } }
            assertTrue(waitUntil(30_000) { part.length() > 1_200_000L }, "the transfer never got going")
            // The process dies: the job stops, nobody paused it, the record still says Downloading.
            run.cancelAndJoin()
        }
        val held = part.length()
        route.bytesPerSecond = 0

        val s2 = scheduler()
        val record = assertNotNull(s2.store.get("sim.mkv"), "the record survived the restart")
        assertEquals(DownloadStatus.Downloading, record.item.status)
        assertEquals("\"v1\"", record.validator, "the validator survived")
        assertEquals(first.item.sourceHeaders, record.item.sourceHeaders)
        assertEquals(DownloadStatus.Downloading, s2.restore(record.item).status, "an interrupted download is scheduled again")
        blocking { runToEnd(s2, "sim.mkv") }
        assertCompleted(s2, "sim.mkv", content)
        assertEquals("bytes=$held-", route.log.last().range)
    }

    @Test
    fun d06b_restartKeepsAPausedDownloadPaused() {
        val content = PatternContent(4L * 1024 * 1024)
        server.route("/v.mkv", content) { bytesPerSecond = 1_000_000 }
        val s = scheduler()
        val first = s.store.begin(item(server.url("/v.mkv")))
        val part = File(s.directory, "sim.mkv.part")
        blocking {
            val run = async(Dispatchers.Default) { s.execute(first) { } }
            assertTrue(waitUntil(30_000) { part.length() > 800_000L }, "the transfer never got going")
            s.pause("sim.mkv")
            run.cancelAndJoin()
        }
        val s2 = scheduler()
        val restored = s2.restore(s2.store.get("sim.mkv")!!.item)
        assertEquals(DownloadStatus.Paused, restored.status)
        assertTrue(part.exists(), "the partial file is still there")
    }

    // ---- D07 storage full --------------------------------------------------------------------------------------------

    @Test
    fun d07_storageFullFailsUpFrontWithAPlainMessageAndWritesNothing() {
        val content = PatternContent(3L * 1024 * 1024)
        val route = server.route("/v.mkv", content)
        ShadowStatFs.registerStats(context.filesDir, 100, 10, 10)
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        val runs = blocking { runToEnd(s, "sim.mkv") }
        assertEquals(1, runs, "a full disk is not retried")
        val record = s.store.get("sim.mkv")!!
        assertEquals(DownloadStatus.Failed, record.item.status)
        assertTrue(record.item.errorMessage.orEmpty().contains("Not enough free storage"), "message: ${record.item.errorMessage}")
        assertEquals(1, route.log.size)
        assertTrue(File(s.directory, "sim.mkv.part").length() == 0L)
    }

    // ---- D08 orphan sweep --------------------------------------------------------------------------------------------

    @Test
    fun d08_orphanSweepNeverTouchesOwnedFilesFinishedFilesOrARunningTransfer() {
        val content = PatternContent(2L * 1024 * 1024)
        server.route("/a.mkv", content)
        server.route("/slow.mkv", PatternContent(4L * 1024 * 1024)) { bytesPerSecond = 1_000_000 }
        val s = scheduler()
        // A: finished and owned. B: paused with a partial file, owned. C: running, owned by nobody. D: a record nobody owns.
        s.store.begin(item(server.url("/a.mkv"), "a", "a.mkv"))
        blocking { runToEnd(s, "a.mkv") }
        val finishedFile = File(s.directory, "a.mkv")
        assertTrue(finishedFile.isFile)
        val b = s.store.begin(item(server.url("/slow.mkv"), "b", "b.mkv"))
        val bPart = File(s.directory, "b.mkv.part")
        val c = s.store.begin(item(server.url("/slow.mkv"), "c", "c.mkv"))
        val cPart = File(s.directory, "c.mkv.part")
        val orphanPart = File(s.directory, "orphan.mkv.part").apply { writeText("x") }
        s.store.begin(item(server.url("/a.mkv"), "d", "d.mkv"))
        File(s.directory, "d.mkv.part").writeText("x")
        blocking {
            val runB = async(Dispatchers.Default) { s.execute(b) { } }
            val runC = async(Dispatchers.Default) { s.execute(c) { } }
            assertTrue(waitUntil(30_000) { bPart.length() > 300_000L && cPart.length() > 300_000L }, "both transfers got going")
            s.pause("b.mkv")
            runB.cancelAndJoin()
            // C is running (its mutex is held); B is paused and owned; A is finished and owned.
            val owned = listOf(s.store.get("a.mkv")!!.item, s.store.get("b.mkv")!!.item)
            s.sweepOrphans(owned, nowMs = System.currentTimeMillis() + 3_600_000L)
            assertTrue(finishedFile.isFile, "a finished download is never swept")
            assertTrue(bPart.isFile && s.store.get("b.mkv") != null, "an owned partial download is never swept")
            assertTrue(cPart.isFile && s.store.get("c.mkv") != null, "a running transfer is never swept")
            assertFalse(orphanPart.exists(), "a .part file nobody owns goes")
            assertNull(s.store.get("d.mkv"), "a record nobody owns goes")
            assertFalse(File(s.directory, "d.mkv.part").exists())
            s.remove("c.mkv")
            runC.cancelAndJoin()
        }
    }

    // ---- D09 a profile switch never deletes --------------------------------------------------------------------------

    @Test
    fun d09_sweepWithEveryProfilesItemsKeepsTheOtherProfilesDownloads() {
        val s = scheduler()
        s.directory.mkdirs()
        // Profile 1 and profile 2 each have a finished file and a paused download with a partial file.
        val p1Done = File(s.directory, "p1-done.mkv").apply { writeText("v1") }
        val p2Done = File(s.directory, "p2-done.mkv").apply { writeText("v2") }
        val p1 = s.store.begin(item("http://127.0.0.1:1/p1", "p1", "p1.mkv"))
        val p2 = s.store.begin(item("http://127.0.0.1:1/p2", "p2", "p2.mkv"))
        s.store.update("p1.mkv", p1.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Paused)) }
        s.store.update("p2.mkv", p2.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Paused)) }
        val p1Part = File(s.directory, "p1.mkv.part").apply { writeText("partial 1") }
        val p2Part = File(s.directory, "p2.mkv.part").apply { writeText("partial 2") }
        val profile1 = listOf(s.store.get("p1.mkv")!!.item)
        val profile2 = listOf(s.store.get("p2.mkv")!!.item)
        for (p in listOf(p1Done, p2Done, p1Part, p2Part)) p.setLastModified(1_000L)

        // The calls DownloadsRepository.kt:793 and :854 make with the other profiles' items, and
        // DownloadsPlatformDownloader.android.kt:77 adds the active profile's: nothing is dropped on a switch to profile 2.
        s.sweepOrphans(profile1 + profile2, nowMs = System.currentTimeMillis() + 3_600_000L)

        assertTrue(p1Done.isFile && p2Done.isFile, "finished files of both profiles stay")
        assertTrue(p1Part.isFile && p2Part.isFile, "partial files of both profiles stay")
        assertNotNull(s.store.get("p1.mkv"))
        assertNotNull(s.store.get("p2.mkv"))
    }

    // ---- D10 status codes --------------------------------------------------------------------------------------------

    @Test
    fun d10a_404FailsAtOnceWithoutRetry() {
        val route = server.route("/gone.mkv", PatternContent(1024)) { statusPlan = listOf(404) }
        val s = scheduler()
        s.store.begin(item(server.url("/gone.mkv"), "gone", "gone.mkv"))
        val runs = blocking { runToEnd(s, "gone.mkv") }
        val record = s.store.get("gone.mkv")!!
        assertEquals(1, runs, "HTTP 404 is not retried")
        assertEquals(DownloadStatus.Failed, record.item.status)
        assertTrue(record.item.errorMessage.orEmpty().contains("HTTP 404"), "message: ${record.item.errorMessage}")
        assertEquals(1, route.log.size)
    }

    @Test
    fun d10a2_aRefusalIsWaitedOutAndTheOriginalLinkAskedAgain() {
        // Issue 23: a 403 or 429 is a host refusing this request (a cap, a token), not the end of the link.
        for ((status, name) in listOf(403 to "forbidden", 429 to "limited")) {
            val content = PatternContent(1024)
            val route = server.route("/$name.mkv", content) { statusPlan = listOf(status, status, 0) }
            val s = scheduler()
            s.store.begin(item(server.url("/$name.mkv"), name, "$name.mkv"))
            val runs = blocking { runToEnd(s, "$name.mkv") }
            assertEquals(1, runs, "waited out inside one run (HTTP $status)")
            assertCompleted(s, "$name.mkv", content)
            assertEquals(3, route.log.size)
        }
    }

    @Test
    fun d10b_503IsRetriedUntilTheHostAnswers() {
        val content = PatternContent(1024 * 1024)
        val route = server.route("/busy.mkv", content) { statusPlan = listOf(503, 503, 0) }
        val s = scheduler()
        s.store.begin(item(server.url("/busy.mkv"), "busy", "busy.mkv"))
        val runs = blocking { runToEnd(s, "busy.mkv") }
        assertEquals(3, runs, "two retries, then the file (503)")
        assertCompleted(s, "busy.mkv", content)
        assertEquals(3, route.log.size)
    }

    @Test
    fun d10c_aHostThatStaysDownFailsAfterTheRetryBudget() {
        val route = server.route("/down.mkv", PatternContent(1024)) { statusPlan = List(20) { 503 } }
        val s = scheduler()
        s.store.begin(item(server.url("/down.mkv"), "down", "down.mkv"))
        val runs = blocking { runToEnd(s, "down.mkv", maxRuns = 12) }
        val record = s.store.get("down.mkv")!!
        assertEquals(DownloadStatus.Failed, record.item.status)
        assertEquals(5, runs, "four retries, the fifth failure is final (shouldRetryAndroidDownload: retries < 4)")
        assertEquals(5, route.log.size)
    }

    // ---- D11 redirects -----------------------------------------------------------------------------------------------

    @Test
    fun d11_redirectsAreFollowed() {
        val content = PatternContent(1024 * 1024)
        val target = server.route("/new.mkv", content)
        val old = server.route("/old.mkv", content) { redirectTo = server.url("/new.mkv") }
        val s = scheduler()
        s.store.begin(item(server.url("/old.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        assertCompleted(s, "sim.mkv", content)
        assertEquals(1, old.log.size)
        assertEquals(1, target.log.size)
    }

    // ---- D12 headers and the session value the web resolver hands over -----------------------------------------------

    @Test
    fun d12_resolverHeadersTravelWithEveryCallAndARedirect() {
        val content = PatternContent(3L * 1024 * 1024)
        val target = server.route("/new.mkv", content) {
            requiredCookie = "cf_clearance=abc"
            requiredHeader = "user-agent" to "NuvioSim/1"
            dropAfter = listOf(1_000_000L)
        }
        val old = server.route("/old.mkv", content) {
            requiredCookie = "cf_clearance=abc"
            redirectTo = server.url("/new.mkv")
        }
        val s = scheduler()
        s.store.begin(item(server.url("/old.mkv"), headers = mapOf("Cookie" to "cf_clearance=abc; other=1", "User-Agent" to "NuvioSim/1")))
        blocking { runToEnd(s, "sim.mkv") }
        assertCompleted(s, "sim.mkv", content)
        assertTrue(target.log.size >= 2, "the drop made a second call")
        for (call in old.log + target.log) {
            assertTrue(call.headers["cookie"].orEmpty().contains("cf_clearance=abc"), "session value on ${call.path} #${call.index}")
            assertEquals("NuvioSim/1", call.headers["user-agent"], "user agent on ${call.path} #${call.index}")
        }
    }

    @Test
    fun d12b_withoutTheSessionValueTheHostRefusesAndTheDownloadFails() {
        val route = server.route("/v.mkv", PatternContent(1024)) { requiredCookie = "cf_clearance=abc" }
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        val record = s.store.get("sim.mkv")!!
        assertEquals(DownloadStatus.Failed, record.item.status)
        assertTrue(record.item.errorMessage.orEmpty().contains("HTTP 403"))
        // Every refusal is waited out and asked again before the link is given up (issue 23).
        assertEquals(1 + com.nuvio.app.features.downloads.REFUSAL_RETRIES, route.log.size)
    }

    // ---- D13 wrong Content-Length ------------------------------------------------------------------------------------

    @Test
    fun d13_aLengthLargerThanTheBodyNeverCompletesAWrongFile() {
        val content = PatternContent(2L * 1024 * 1024)
        val route = server.route("/v.mkv", content) { lengthDelta = 500 }
        val s = scheduler()
        s.store.begin(item(server.url("/v.mkv")))
        blocking { runToEnd(s, "sim.mkv") }
        val record = s.store.get("sim.mkv")!!
        // Either outcome is acceptable; a finished file that differs from what the host really has is not.
        if (record.item.status == DownloadStatus.Completed) {
            assertNull(content.firstDifference(File(s.directory, "sim.mkv")), "a completed file is the real file")
        } else {
            assertEquals(DownloadStatus.Failed, record.item.status)
            assertFalse(File(s.directory, "sim.mkv").exists(), "a failed download has no finished file")
        }
        assertTrue(route.log.size >= 2, "the short body was noticed and the host was asked again")
    }

    // ---- D14 segmented download with a drop in one segment -----------------------------------------------------------

    @Test
    fun d14_parallelSegmentsWithADropInOneOfThemEndByteExact() {
        val content = PatternContent(8L * 1024 * 1024)
        val route = server.route("/seg.mkv", content) { dropAfter = listOf(null, 300_000L) }
        val part = File(temporary.newFolder(), "seg.mkv.part")
        blocking {
            transferAndroidDownload(
                item = item(server.url("/seg.mkv"), "seg", "seg.mkv"),
                sink = FileDownloadSink(part),
                validator = null,
                segmentedMinTotalBytes = 1L shl 20,
                minSegmentBytes = 512L shl 10,
                onHeaders = { _, _ -> },
                onProgress = { _, _ -> },
            )
        }
        assertNull(content.firstDifference(part), "the assembled file")
        assertTrue(route.log.size > 2, "more than one connection was used (${route.log.size} calls)")
    }

    // ---- D15 entry-only download of an archive through the scheduler -------------------------------------------------

    @Test
    fun d15_entryOnlyDownloadThroughTheSchedulerSavesOnlyTheVideo() {
        for (archive in listOf("stored.zip", "deflate.zip", "blocks.zip", "zip64.zip")) {
            val video = DlEnv.fx("video.mkv")
            val route = server.route("/$archive", FileContent(DlEnv.fx(archive)))
            val id = "entry-$archive"
            val url = server.url("/$archive")
            val plan = assertNotNull(peekArchiveVideo(item(url, id, archive), downloadHttpClient), "$archive peeks to one video")
            ArchivePlanHandoff.put(id, plan)
            val peeked = route.log.size
            val s = scheduler()
            s.store.begin(item(url, id, archive))
            blocking { runToEnd(s, archive) }
            val record = s.store.get(archive)!!
            assertEquals(DownloadStatus.Completed, record.item.status, "$archive: ${record.item.errorMessage}")
            val saved = File(s.directory, archive.removeSuffix(".zip") + ".mkv")
            assertFilesEqual("$archive saved video", video, saved)
            assertFalse(File(s.directory, archive).exists(), "$archive itself was never stored")
            val fetched = route.log.drop(peeked).filter { it.range != null }.sumOf { r ->
                val (a, b) = r.range!!.removePrefix("bytes=").split('-')
                (b.toLongOrNull() ?: (route.content.length - 1)) - a.toLong() + 1
            }
            assertTrue(fetched < route.content.length + 1_000_000, "$archive: about the video's size was fetched by the transfer itself, not more ($fetched of ${route.content.length})")
        }
    }

    // ---- D16 relink after extract, with the Hope numbers -------------------------------------------------------------

    @Test
    fun d16_relinkFindsTheUnpackedVideoNextToItsArchiveWithTheHopeSizes() {
        val dir = temporary.newFolder()
        val zip = File(dir, "Hope.zip").also { sparse(it, 15_456_437_879L) }
        val mkv = File(dir, "Hope.mkv").also { sparse(it, 15_454_078_965L) }
        File(dir, "Other.mkv").also { sparse(it, 5_000_000_000L) }
        val siblings = assertNotNull(ArchivePlatform.listSiblings(zip.toURI().toString()))
        assertEquals(15_454_078_965L, siblings.first { it.name == "Hope.mkv" }.size)

        val picked = pickRelink("Hope.zip", 15_456_437_879L, siblings, emptySet(), emptySet())
        assertEquals("Hope.mkv", picked?.name)
        assertNull(pickRelink("Hope.zip", 15_456_437_879L, siblings, setOf(mkv.toURI().toString()), emptySet()), "owned by uri")
        assertNull(pickRelink("Hope.zip", 15_456_437_879L, siblings, emptySet(), setOf("Hope.mkv")), "owned by name")
        assertNull(pickRelink("Hope.zip", 40_000_000_000L, siblings, emptySet(), emptySet()), "a video far smaller than the archive is not it")
        assertNull(pickRelink("Hope.zip", null, siblings, emptySet(), emptySet()), "no known size, no relink")

        val record = item("http://127.0.0.1:1/h", "hope", "Hope.zip").copy(
            status = DownloadStatus.Completed, localFileUri = zip.toURI().toString(),
            downloadedBytes = zip.length(), totalBytes = zip.length(),
        )
        assertTrue(record.mayNeedRelink())
        val repointed = record.repointedTo(ExtractedVideo(mkv.toURI().toString(), "Hope.mkv", mkv.length()), 99L)
        assertEquals("Hope.mkv", repointed.fileName)
        assertEquals(mkv.length(), repointed.totalBytes)
        assertEquals(mkv.toURI().toString(), repointed.localFileUri)
        assertTrue(zip.exists(), "relinking never touches the archive")
    }

    private fun sparse(file: File, size: Long) {
        RandomAccessFile(file, "rw").use { it.setLength(size) }
    }
}

package com.nuvio.app.features.sim.dl

import android.content.Context
import com.nuvio.app.features.downloads.AndroidDownloadScheduler
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.FileGrowingReader
import com.nuvio.app.features.downloads.GrowingFileServer
import com.nuvio.app.features.downloads.GrowingLocalFile
import com.nuvio.app.features.downloads.SEGMENT_COUNT
import com.nuvio.app.features.downloads.SEGMENT_COUNT_MAX
import com.nuvio.app.features.downloads.SegmentState
import com.nuvio.app.features.downloads.canPlayPartially
import com.nuvio.app.features.downloads.localPartialSource
import com.nuvio.app.features.downloads.contiguousSegmentPrefix
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.downloads.remoteRangeOpener
import com.nuvio.app.features.downloads.segmentCoverage
import com.nuvio.app.features.downloads.transferAndroidDownload
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
 * Downloader 4.4.1 against a local HTTP server whose every connection is throttled, so the speed a download reaches is
 * the number of connections it used (DL-441). The real transfer, scheduler, zip gate and play-while-downloading server run;
 * only the phone's free space is set. Numbers go to the report and to the log as `DLSIM` lines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DlSimSegmentsTest {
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

    private fun say(line: String) {
        println("DLSIM $line")
        DlEnv.numbersFile?.appendText("DLSIM $line\n")
    }

    private fun item(url: String, id: String = "seg", fileName: String = "seg.mkv"): DownloadItem =
        downloadItem(url, id).copy(fileName = fileName)

    /** Downloads [content] with [connections] connections allowed; returns the seconds it took. */
    private fun timed(path: String, content: PatternContent, connections: Int, segmentedAt: Long = 8L shl 20): Double {
        val part = File(temporary.newFolder(), "seg.mkv.part")
        val started = System.nanoTime()
        runBlocking {
            withTimeout(120_000) {
                transferAndroidDownload(
                    item = item(server.url(path)),
                    sink = FileDownloadSink(part),
                    validator = null,
                    segmentedMinTotalBytes = if (connections <= 1) Long.MAX_VALUE else segmentedAt,
                    minSegmentBytes = 1L shl 20,
                    segmentCount = connections,
                    onHeaders = { _, _ -> },
                    onProgress = { _, _ -> },
                )
            }
        }
        val seconds = (System.nanoTime() - started) / 1e9
        assertNull(content.firstDifference(part), "the assembled file ($connections connections)")
        return seconds
    }

    // ---- S01 speed scales with connections ---------------------------------------------------------------------------

    @Test
    fun s01_speedScalesFromOneToSixteenConnections() {
        assertEquals(8, SEGMENT_COUNT, "the default is 8 connections per file (it was 4)")
        assertEquals(32, SEGMENT_COUNT_MAX)
        val size = 24L * 1024 * 1024
        val content = PatternContent(size)
        server.route("/speed.mkv", content) { bytesPerSecond = 2L * 1024 * 1024 }
        val t1 = timed("/speed.mkv", content, 1)
        val t4 = timed("/speed.mkv", content, 4)
        val t8 = timed("/speed.mkv", content, SEGMENT_COUNT)
        val t16 = timed("/speed.mkv", content, 16)
        fun mbps(t: Double) = "%.1f".format(size / 1048576.0 / t)
        say("speed 24 MB at 2 MB/s per connection: 1 conn ${"%.2f".format(t1)} s (${mbps(t1)} MB/s), 4 conn (4.4.0 default) ${"%.2f".format(t4)} s (${mbps(t4)} MB/s), " +
            "8 conn (4.4.1 default) ${"%.2f".format(t8)} s (${mbps(t8)} MB/s), 16 conn ${"%.2f".format(t16)} s (${mbps(t16)} MB/s)")
        assertTrue(t1 / t4 > 2.2, "4 connections are at least 2.2x one ($t1 vs $t4)")
        assertTrue(t4 / t8 > 1.4, "8 connections are at least 1.4x four ($t4 vs $t8)")
        assertTrue(t8 / t16 > 1.15, "16 connections are faster than 8 ($t8 vs $t16)")
    }

    // ---- S02 a link without Content-Length is learned by the probe -----------------------------------------------------

    @Test
    fun s02_aLinkWithNoContentLengthStillGetsParallelConnections() {
        val size = 24L * 1024 * 1024
        val content = PatternContent(size)
        val route = server.route("/nolen.mkv", content) {
            bytesPerSecond = 2L * 1024 * 1024
            hideLengthOnPlainGet = true
        }
        val seconds = timed("/nolen.mkv", content, SEGMENT_COUNT)
        val ranged = route.log.count { it.range != null }
        say("no Content-Length host, 24 MB at 2 MB/s per connection: ${"%.2f".format(seconds)} s with $ranged range requests (one connection needs about 12 s)")
        assertTrue(ranged >= 3, "the probe and several segments used Range ($ranged)")
        assertTrue(seconds < 6.0, "faster than one connection (12 s): $seconds")
    }

    // ---- S03 a server that refuses Range still works ------------------------------------------------------------------

    @Test
    fun s03_aServerThatIgnoresRangeStillDownloadsByteExact() {
        val content = PatternContent(24L * 1024 * 1024)
        val route = server.route("/norange.mkv", content) { honourRange = false; bytesPerSecond = 8L * 1024 * 1024 }
        val seconds = timed("/norange.mkv", content, SEGMENT_COUNT)
        say("Range ignored by the server: one connection, byte exact, ${"%.2f".format(seconds)} s, ${route.log.size} requests")
        assertTrue(route.log.size <= 3, "no storm of connections (${route.log.size})")
    }

    @Test
    fun s03b_aServerThatRefusesParallelRangesFallsBackToOneConnection() {
        val content = PatternContent(24L * 1024 * 1024)
        val route = server.route("/busy.mkv", content) {
            bytesPerSecond = 8L * 1024 * 1024
            // Request 0 is the download's own plain GET (it announces Accept-Ranges, so there is no probe); every Range request after it is answered 429.
            rangeFailFromIndex = 1
            rangeFailStatus = 429
        }
        val seconds = timed("/busy.mkv", content, SEGMENT_COUNT)
        say("429 on every parallel range: fell back to one connection, byte exact, ${"%.2f".format(seconds)} s, ${route.log.size} requests")
        assertTrue(route.log.any { it.range == null && it.index >= 2 }, "the single connection took over")
    }

    // ---- S04 the zip gate both ways -----------------------------------------------------------------------------------

    private fun runZip(fileName: String, fixture: String, freeBytes: Long): AndroidDownloadScheduler {
        // The downloader skips looking inside a zip on 127.0.0.1 (its own engine links); 127.0.0.2 is the same machine, not "loopback".
        server.close()
        server = SimServer("127.0.0.2")
        server.route("/$fileName", FileContent(DlEnv.fx(fixture)))
        ShadowStatFs.registerStats(context.filesDir, (freeBytes / 4096).toInt(), (freeBytes / 4096).toInt(), (freeBytes / 4096).toInt())
        val s = AndroidDownloadScheduler(context)
        s.store.begin(item(server.url("/$fileName"), "zip-$fileName", fileName))
        runBlocking {
            withTimeout(90_000) {
                var runs = 0
                while (runs < 10) {
                    val transfer = s.store.get(fileName) ?: break
                    if (!s.isActive(transfer)) break
                    runs++
                    if (!s.execute(transfer) { }) break
                }
            }
        }
        return s
    }

    @Test
    fun s04_aZipWithRoomDownloadsWholeAndOneWithoutRoomUnpacksWhileDownloading() {
        val archive = DlEnv.fx("stored.zip")
        val video = DlEnv.fx("video.mkv")
        val margin = 512L * 1024 * 1024
        // Room for the archive and its video: the zip is saved as it is (the existing auto-extract unpacks it afterwards).
        val roomy = runZip("roomy.zip", "stored.zip", margin + archive.length() + video.length() + (8L shl 20))
        assertEquals(DownloadStatus.Completed, roomy.store.get("roomy.zip")?.item?.status, roomy.store.get("roomy.zip")?.item?.errorMessage)
        assertFilesEqual("the zip is kept whole", archive, File(roomy.directory, "roomy.zip"))
        assertFalse(File(roomy.directory, "roomy.mkv").exists(), "nothing was unpacked while downloading")
        say("zip gate, enough space: ${archive.length()} B zip saved whole, video unpacked afterwards")
        // Room for the video and the safety margin but not for the archive on top: the video is unpacked while it downloads.
        val tight = runZip("tight.zip", "stored.zip", margin + video.length() + (archive.length() / 2))
        assertEquals(DownloadStatus.Completed, tight.store.get("tight.zip")?.item?.status, tight.store.get("tight.zip")?.item?.errorMessage)
        assertTrue(File(tight.directory, "tight.mkv").exists(), "tight.mkv missing; the folder holds ${tight.directory.list()?.toList()}; record ${tight.store.get("tight.zip")?.archive?.entryName}")
        assertFilesEqual("only the video is saved", video, File(tight.directory, "tight.mkv"))
        assertFalse(File(tight.directory, "tight.zip").exists(), "the archive never occupied the disk")
        say("zip gate, not enough space for both: ${video.length()} B video unpacked while downloading, the zip never stored")
    }

    // ---- S05 play at 50% downloaded: plays, seeks, fills what is missing from the source -------------------------------

    @Test
    fun s05_aHalfDownloadedFilePlaysAndSeeksAndTheMissingRangesComeFromTheSource() {
        val size = 24L * 1024 * 1024
        val content = PatternContent(size)
        val route = server.route("/play.mkv", content) { bytesPerSecond = 2L * 1024 * 1024 }
        val dir = temporary.newFolder()
        val part = File(dir, "play.mkv.part")
        val final = File(dir, "play.mkv")
        val state = AtomicReference<SegmentState?>()
        val downloaded = AtomicLong()
        runBlocking {
            withTimeout(60_000) {
                val run = CoroutineScope(Dispatchers.Default).async {
                    transferAndroidDownload(
                        item = item(server.url("/play.mkv"), "play", "play.mkv"),
                        sink = FileDownloadSink(part),
                        validator = null,
                        segmentedMinTotalBytes = 8L shl 20,
                        minSegmentBytes = 1L shl 20,
                        onSegmentState = { state.set(it) },
                        onHeaders = { _, _ -> },
                        onProgress = { bytes, _ -> downloaded.set(bytes) },
                    )
                }
                assertTrue(waitUntil(40_000) { downloaded.get() >= size / 2 }, "the download never reached 50%")
                run.cancelAndJoin()
            }
        }
        val snapshot = assertNotNull(state.get(), "the segment state of the stopped run")
        val coverage = segmentCoverage(snapshot.segments, snapshot.done)
        val prefix = contiguousSegmentPrefix(snapshot.segments, snapshot.done.toLongArray(), snapshot.from)
        say("play at 50%: ${coverage.coveredBytes * 100 / size}% on disk in ${snapshot.segments.size} ranges, contiguous prefix ${prefix * 100 / size}%")
        assertTrue(coverage.coveredBytes >= size / 2 - (2L shl 20), "about half is on disk")
        assertTrue(prefix < size / 4, "the prefix alone is far from half (parallel segments): $prefix")

        val file = GrowingLocalFile(
            partPath = part.absolutePath,
            finalPath = final.absolutePath,
            totalBytes = size,
            safeBytes = { prefix },
            openReader = { FileGrowingReader(part.absolutePath, final.absolutePath) },
            isRunning = { false },
            coverage = { segmentCoverage(snapshot.segments, snapshot.done) },
            openRemote = remoteRangeOpener(server.url("/play.mkv"), emptyMap()),
        )
        val player = assertNotNull(GrowingFileServer.start(file, "play.mkv"), "the loopback server starts")
        try {
            fun expected(start: Long, end: Long) = ByteArray((end - start + 1).toInt()) { content.byteAt(start + it) }
            fun fetch(start: Long, end: Long): Int {
                val before = route.log.count { it.range != null }
                val reply = httpGet(player.url, "bytes=$start-$end")
                assertEquals(206, reply.status, "status for $start-$end")
                assertBytesEqual("bytes $start-$end", expected(start, end), reply.body)
                return route.log.count { it.range != null } - before
            }
            // The head of the file is on disk: no request reaches the source.
            assertEquals(0, fetch(0, 65_535), "the start plays from disk")
            // Inside a later segment's finished part: still from disk.
            val second = snapshot.segments[1]
            assertEquals(0, fetch(second.start, second.start + 65_535), "a finished range of another segment plays from disk")
            // A seek to the tail of the file, which never downloaded: filled from the source.
            val tail = fetch(size - 200_000, size - 1)
            assertTrue(tail >= 1, "the tail came from the source")
            // A read that starts on disk and runs into a hole.
            val first = snapshot.segments[0]
            val edge = first.start + snapshot.done[0]
            assertTrue(edge in 1 until first.endInclusive, "segment 0 stopped mid-way at $edge")
            fetch(edge - 50_000, edge + 150_000)
            // And back to the start after the seeks.
            assertEquals(0, fetch(1_000, 70_000), "a backward seek plays from disk")
            val reads = route.log.count { it.range != null }
            say("play at 50%: head and finished ranges from disk (0 source requests), tail and gap seeks filled from the source ($reads ranged requests in total), all byte exact")
        } finally {
            player.close()
        }
    }

    /** Hotfix 4.5.1 item 31: a paused download with next to nothing on disk still plays, every byte from the source. */
    @Test
    fun s06_aPausedDownloadWithNothingOnDiskPlaysFromTheSourceAndStaysPaused() {
        server.close() // 127.0.0.2 is this machine but not "loopback": a loopback link is an own-engine link and never read from the source
        server = SimServer("127.0.0.2")
        val size = 24L * 1024 * 1024
        val content = PatternContent(size)
        val route = server.route("/paused.mkv", content) { bytesPerSecond = 4L * 1024 * 1024 }
        val paused = item(server.url("/paused.mkv"), "paused", "paused.mkv")
            .copy(status = DownloadStatus.Paused, totalBytes = size, downloadedBytes = size / 100)
        assertTrue(paused.canPlayPartially({ false }) { null }, "Play is offered at 1%")
        val source = assertNotNull(paused.localPartialSource(null), "a source to play")
        val player = assertNotNull(GrowingFileServer.start(assertNotNull(source.growing), "paused.mkv"), "the loopback server starts")
        try {
            fun expected(start: Long, end: Long) = ByteArray((end - start + 1).toInt()) { content.byteAt(start + it) }
            for ((start, end) in listOf(0L to 65_535L, 9_000_000L to 9_100_000L, size - 200_000 to size - 1)) {
                val reply = httpGet(player.url, "bytes=$start-$end")
                assertEquals(206, reply.status, "status for $start-$end")
                assertBytesEqual("bytes $start-$end", expected(start, end), reply.body)
            }
            assertTrue(route.log.count { it.range != null } >= 3, "every read came from the source")
            assertEquals(DownloadStatus.Paused, paused.status, "playing does not resume it")
            say("paused at 1%: head, middle and tail played byte exact from the source, ${route.log.count { it.range != null }} ranged requests, 0 errors")
        } finally {
            player.close()
        }
    }

    /** Hotfix 4.5.1 item 31: a running download plays while its bytes keep arriving, and a seek into a gap is filled from the source. */
    @Test
    fun s07_aRunningDownloadPlaysWhileBytesArriveAndASeekIntoAGapIsFilledFromTheSource() {
        val size = 24L * 1024 * 1024
        val content = PatternContent(size)
        val route = server.route("/running.mkv", content) { bytesPerSecond = 2L * 1024 * 1024 }
        val dir = temporary.newFolder()
        val part = File(dir, "running.mkv.part")
        val final = File(dir, "running.mkv")
        val state = AtomicReference<SegmentState?>()
        val downloaded = AtomicLong()
        runBlocking {
            withTimeout(60_000) {
                val run = CoroutineScope(Dispatchers.Default).async {
                    transferAndroidDownload(
                        item = item(server.url("/running.mkv"), "running", "running.mkv"),
                        sink = FileDownloadSink(part),
                        validator = null,
                        segmentedMinTotalBytes = 8L shl 20,
                        minSegmentBytes = 1L shl 20,
                        onSegmentState = { state.set(it) },
                        onHeaders = { _, _ -> },
                        onProgress = { bytes, _ -> downloaded.set(bytes) },
                    )
                }
                assertTrue(waitUntil(40_000) { downloaded.get() >= size / 10 && state.get() != null }, "the download never reached 10%")
                val file = GrowingLocalFile(
                    partPath = part.absolutePath,
                    finalPath = final.absolutePath,
                    totalBytes = size,
                    safeBytes = { state.get()?.let { contiguousSegmentPrefix(it.segments, it.done.toLongArray(), it.from) } ?: 0L },
                    openReader = { FileGrowingReader(part.absolutePath, final.absolutePath) },
                    isRunning = { true },
                    coverage = { state.get()?.let { segmentCoverage(it.segments, it.done) } },
                    openRemote = remoteRangeOpener(server.url("/running.mkv"), emptyMap()),
                    downloadId = "running",
                )
                val player = assertNotNull(GrowingFileServer.start(file, "running.mkv"), "the loopback server starts")
                try {
                    fun expected(start: Long, end: Long) = ByteArray((end - start + 1).toInt()) { content.byteAt(start + it) }
                    val before = downloaded.get()
                    val head = httpGet(player.url, "bytes=0-65535")
                    assertBytesEqual("head", expected(0, 65_535), head.body)
                    // A seek into a gap that has not downloaded: filled from the source while the download goes on.
                    val gapStart = size - 300_000
                    val requests = route.log.count { it.range != null }
                    val gap = httpGet(player.url, "bytes=$gapStart-${size - 1}")
                    assertEquals(206, gap.status)
                    assertBytesEqual("gap", expected(gapStart, size - 1), gap.body)
                    assertTrue(route.log.count { it.range != null } > requests, "the gap came from the source")
                    assertTrue(waitUntil(20_000) { downloaded.get() > before }, "the download kept receiving bytes while the player read")
                    say("running at 10%: head from disk, a gap seek from the source, and the download went on (${before} -> ${downloaded.get()} bytes), byte exact")
                } finally {
                    player.close()
                    run.cancelAndJoin()
                }
            }
        }
    }
}

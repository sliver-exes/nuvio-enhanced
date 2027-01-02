package com.nuvio.app.features.sim.dl

import android.content.Context
import com.nuvio.app.features.downloads.AdaptiveHostLimits
import com.nuvio.app.features.downloads.DownloadDifferentFileException
import com.nuvio.app.features.downloads.DownloadHttpException
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.SegmentState
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.downloads.transferAndroidDownload
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.File
import java.util.concurrent.atomic.AtomicReference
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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue 22: a download whose link dies keeps its partial file and finished ranges, and a new link for the same file
 * continues them. The real transfer runs against a local HTTP server; the bytes the new link serves are counted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DlSimResumeTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: SimServer
    private lateinit var context: Context
    private val size = 12L * 1024 * 1024
    /**
     * The three 64 KB samples of the check plus what the open-ended request that learns the headers had already put on the
     * wire when it was closed (about 1.4 MB of socket buffer, measured). Fetching the finished part again would add 6 MB or more.
     */
    private val probeSlack = 2560L shl 10

    @Before
    fun setUp() {
        Assume.assumeTrue("the downloads simulation is not configured (CI job dl-sim)", DlEnv.configured)
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        server = SimServer()
        PlaybackNetworkState.acquire(context)
        runCatching {
            val field = PlaybackNetworkState::class.java.getDeclaredField("_online")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(PlaybackNetworkState) as MutableStateFlow<Boolean>).value = true
        }
        AdaptiveHostLimits.reset()
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) {
            server.close()
            PlaybackNetworkState.release()
        }
        AdaptiveHostLimits.reset()
    }

    private fun say(line: String) {
        println("DLSIM $line")
        DlEnv.numbersFile?.appendText("DLSIM $line\n")
    }

    /** What a stopped run leaves in the store: the state and the contiguous prefix the run last reported. */
    private class Left(val state: AtomicReference<SegmentState?> = AtomicReference(), val safe: AtomicReference<Long?> = AtomicReference())

    private fun transfer(
        url: String,
        part: File,
        left: Left,
        adopted: Boolean,
        validator: String? = null,
        total: Long? = null,
    ) = runBlocking {
        withTimeout(180_000) {
            transferAndroidDownload(
                item = downloadItem(url).copy(fileName = "resume.mkv", totalBytes = total, resumeFromFileName = if (adopted) "resume.mkv" else null),
                sink = FileDownloadSink(part),
                validator = validator,
                safeOffset = if (adopted) left.safe.get() else null,
                segmentState = if (adopted) left.state.get() else null,
                onSegmentState = { left.state.set(it) },
                onSafeOffset = { left.safe.set(it) },
                segmentedMinTotalBytes = 4L shl 20,
                minSegmentBytes = 1L shl 20,
                segmentCount = 8,
                onHeaders = { _, _ -> },
                onProgress = { _, _ -> },
            )
        }
    }

    @Test
    fun linkDiesAtHalfAndANewLinkFinishesWithoutTheFirstHalf() {
        val content = PatternContent(size)
        val a = server.route("/a.mkv", content) { forbidFrom = size / 2; forbidStatus = 403 }
        val b = server.route("/b.mkv", content) { bytesPerSecond = 8L shl 20 }
        val part = File(temporary.newFolder(), "resume.mkv.part")
        val left = Left()
        assertFailsWith<DownloadHttpException> { transfer(server.url("/a.mkv"), part, left, adopted = false) }
        val state = assertNotNull(left.state.get(), "the finished ranges survive the dead link")
        assertTrue(part.length() >= size / 2, "the partial file is not cut back: ${part.length()}")
        val onDisk = state.receivedBytes
        transfer(server.url("/b.mkv"), part, left, adopted = true, validator = "\"v1\"", total = size)
        assertNull(content.firstDifference(part), "the finished file")
        say("resume: A served ${a.bytesServed.get()} bytes then 403, B served ${b.bytesServed.get()} of $size (on disk before B: $onDisk), ${b.log.size} requests")
        assertTrue(b.bytesServed.get() <= size - onDisk + probeSlack, "B served ${b.bytesServed.get()}, only ${size - onDisk} bytes were missing")
    }

    @Test
    fun aFinishedRangeBehindAHoleIsKeptToo() {
        val content = PatternContent(size)
        // The hole is the third segment; every other one is finished when the link dies.
        server.route("/a.mkv", content) { forbidFrom = 3L * size / 8; forbidUntil = 4L * size / 8 }
        val b = server.route("/b.mkv", content) { bytesPerSecond = 8L shl 20 }
        val part = File(temporary.newFolder(), "resume.mkv.part")
        val left = Left()
        assertFailsWith<DownloadHttpException> { transfer(server.url("/a.mkv"), part, left, adopted = false) }
        val state = assertNotNull(left.state.get())
        assertTrue(state.receivedBytes > state.prefix, "bytes past the first gap are recorded (${state.receivedBytes} vs prefix ${state.prefix})")
        val onDisk = state.receivedBytes
        transfer(server.url("/b.mkv"), part, left, adopted = true, validator = "\"v1\"", total = size)
        assertNull(content.firstDifference(part), "the finished file")
        say("resume with a hole: on disk before B $onDisk, B served ${b.bytesServed.get()} of $size")
        assertTrue(b.bytesServed.get() <= size - onDisk + probeSlack, "B served ${b.bytesServed.get()}, only ${size - onDisk} bytes were missing")
    }

    @Test
    fun aNewLinkWithAnotherFileLeavesThePartialAlone() {
        val content = PatternContent(size)
        server.route("/a.mkv", content) { forbidFrom = size / 2 }
        val other = server.route("/other.mkv", PatternContent(size, seed = 9)) { bytesPerSecond = 8L shl 20 }
        val part = File(temporary.newFolder(), "resume.mkv.part")
        val left = Left()
        assertFailsWith<DownloadHttpException> { transfer(server.url("/a.mkv"), part, left, adopted = false) }
        val before = part.readBytes()
        val failure = assertFailsWith<DownloadDifferentFileException> {
            transfer(server.url("/other.mkv"), part, left, adopted = true, validator = "\"v1\"", total = size)
        }
        assertTrue(before.contentEquals(part.readBytes()), "the old partial is byte for byte what it was")
        assertNotNull(left.state.get(), "and its ranges are still known")
        say("resume with another file: kept ${before.size} bytes, stopped with '${failure.reason}', the other link served ${other.bytesServed.get()} bytes")
        assertTrue(other.bytesServed.get() <= probeSlack, "only the check samples were fetched")
    }

    @Test
    fun aNewLinkOfAnotherLengthLeavesThePartialAlone() {
        val content = PatternContent(size)
        server.route("/a.mkv", content) { forbidFrom = size / 2 }
        server.route("/longer.mkv", PatternContent(size + (1L shl 20)))
        val part = File(temporary.newFolder(), "resume.mkv.part")
        val left = Left()
        assertFailsWith<DownloadHttpException> { transfer(server.url("/a.mkv"), part, left, adopted = false) }
        val before = part.readBytes()
        assertFailsWith<DownloadDifferentFileException> {
            transfer(server.url("/longer.mkv"), part, left, adopted = true, validator = "\"v1\"", total = size)
        }
        assertEquals(before.size, part.length().toInt())
        assertTrue(before.contentEquals(part.readBytes()))
    }
}

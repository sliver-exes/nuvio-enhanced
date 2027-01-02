package com.nuvio.app.features.sim.dl

import android.content.Context
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.downloads.transferAndroidDownload
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.File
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
import kotlin.test.assertNull

/**
 * Issue 23: a link that finishes in another downloader but fails here with 403 after a few percent. Each test is one
 * way a host can refuse a client that opens several connections or drops its session; each must end byte exact.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DlSimHostsTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: SimServer
    private lateinit var context: Context
    private val size = 12L * 1024 * 1024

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
        resetHostLimits()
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

    private fun run(path: String, content: PatternContent, item: DownloadItem = downloadItem(server.url(path)).copy(fileName = "host.mkv")): File {
        val part = File(temporary.newFolder(), "host.mkv.part")
        runBlocking {
            withTimeout(120_000) {
                transferAndroidDownload(
                    item = item.copy(sourceUrl = server.url(path)),
                    sink = FileDownloadSink(part),
                    validator = null,
                    segmentedMinTotalBytes = 4L shl 20,
                    minSegmentBytes = 1L shl 20,
                    segmentCount = 8,
                    onHeaders = { _, _ -> },
                    onProgress = { _, _ -> },
                )
            }
        }
        assertNull(content.firstDifference(part), "the assembled file")
        return part
    }

    @Test
    fun a_perLinkConnectionCapWithLingeringConnections() {
        val content = PatternContent(size)
        val route = server.route("/cap.mkv", content) { maxConcurrent = 2; lingerMs = 600; bytesPerSecond = 4L shl 20 }
        run("/cap.mkv", content)
        say("host a (cap 2, cut connections linger 600 ms): byte exact, ${route.bytesServed.get()} bytes served of $size, ${route.log.size} requests")
    }

    @Test
    fun b_shortLivedSignedRedirectTarget() {
        val content = PatternContent(size)
        server.route("/signed.mkv", content) { tokenTtlMs = 800; bytesPerSecond = 3L shl 20 }
        val origin = server.route("/origin.mkv", content) { tokenRedirectTo = "/signed.mkv" }
        run("/origin.mkv", content)
        say("host b (signed target valid 800 ms): byte exact, ${origin.log.size} requests to the original link")
    }

    @Test
    fun c1_browserUserAgentRequiredOnEveryRequest() {
        val content = PatternContent(size)
        server.route("/ua.mkv", content) { requiredUserAgentPrefix = "Mozilla/5.0" }
        run("/ua.mkv", content, downloadItem("").copy(fileName = "host.mkv", sourceHeaders = emptyMap()))
        say("host c1 (User-Agent must be a browser's, none given with the link): byte exact")
    }

    @Test
    fun c2_sessionCookieFromTheFirstResponseRequiredOnRangeRequests() {
        val content = PatternContent(size)
        server.route("/session.mkv", content) { sessionCookie = "sid=abc123" }
        run("/session.mkv", content)
        say("host c2 (cookie handed out on the first response, required by Range requests): byte exact")
    }

    @Test
    fun d_headRejectedAndFirstProbeRefused() {
        val content = PatternContent(size)
        val route = server.route("/head.mkv", content) {
            rejectHead = true
            hideLengthOnPlainGet = true
            statusPlan = listOf(0, 403)
        }
        run("/head.mkv", content)
        say("host d (HEAD refused, first Range probe refused): byte exact, ${route.log.size} requests")
    }

    @Test
    fun e_tokenBoundToOneConnection() {
        val content = PatternContent(size)
        val route = server.route("/one.mkv", content) { maxConcurrent = 1; lingerMs = 600; bytesPerSecond = 6L shl 20 }
        run("/one.mkv", content)
        say("host e (one connection at a time, cut connections linger): byte exact, ${route.bytesServed.get()} bytes served of $size")
    }
}

/** Forgets what the downloader remembered about hosts between tests. */
internal fun resetHostLimits() = com.nuvio.app.features.downloads.AdaptiveHostLimits.reset()

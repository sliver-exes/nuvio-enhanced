package com.nuvio.app.features.sim.svc

import android.content.Context
import android.os.Looper
import androidx.work.testing.WorkManagerTestInitHelper
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.BrowserDownloadArtwork
import com.nuvio.app.features.downloads.AddLinkProbe
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.ForkAddLink
import com.nuvio.app.features.downloads.ForkNameArtwork
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.player.PlaybackNetworkState
import com.nuvio.app.features.rclone.ArtOnlineTestHooks
import com.nuvio.app.features.rclone.RcloneArt
import com.nuvio.app.features.rclone.RcloneArtOnline
import com.nuvio.app.features.rclone.RcloneTextStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Issue 450 items 25 and 26, against a local server and the real downloader.
 *  a1: Add link: a pasted URL is probed once for its name (Content-Disposition) and size, then handed to the normal
 *      downloader, finishes byte for byte, and the record gets its poster from the file name.
 *  a2: a web page and a 404 are told apart at the probe and nothing is queued.
 *  b1: backfill: an old record without a poster gets one from its file name; a plain-named record stays as it is and
 *      its name is never sent to the lookup.
 * The TMDB answers are the lookup's test hook; everything else is the app's code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddUrl450SimTest {
    private class MemStore : RcloneTextStore {
        val files = ConcurrentHashMap<String, String>()
        override fun read(path: String): String? = files[path]
        override fun write(path: String, text: String) { files[path] = text }
    }

    private lateinit var server: SimServer
    private lateinit var context: Context
    private val asked = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        server = SimServer("127.0.0.1")
        PlaybackNetworkState.acquire(context)
        runCatching {
            val field = PlaybackNetworkState::class.java.getDeclaredField("_online")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(PlaybackNetworkState) as MutableStateFlow<Boolean>).value = true
        }
        RcloneArt.testStore = MemStore()
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url ->
                asked += url.replace("%20", " ").replace("+", " ")
                if (url.replace("%20", " ").replace("+", " ").contains("query=Kill Boksoon")) {
                    """{"results":[{"id":1,"media_type":"movie","title":"Kill Boksoon","release_date":"2023-03-31","poster_path":"/kb.jpg"}]}"""
                } else {
                    """{"results":[]}"""
                }
            },
            post = { _, _ -> error("no AniList here") },
            tmdbKey = "k",
            imdbFor = { "tt0000001" },
        )
    }

    @After
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArt.testStore = null
        for (name in listOf("downloadScheduler", "appContext")) {
            runCatching {
                DownloadsPlatformDownloader::class.java.getDeclaredField(name).apply { isAccessible = true }.set(DownloadsPlatformDownloader, null)
            }
        }
        if (::server.isInitialized) server.close()
        PlaybackNetworkState.release()
    }

    private fun waitFor(what: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun serve(path: String, handler: (SimRequest) -> SimReply) {
        server.on("GET", path, handler)
        server.on("HEAD", path, handler)
    }

    private fun item(id: String): DownloadItem? = DownloadsRepository.uiState.value.items.firstOrNull { it.id == id }

    /** Runs the transfer the repository started, as the system's job does, then lets the repository see it finish. */
    private fun driveToCompleted(id: String, name: String): DownloadItem {
        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        runBlocking {
            withTimeout(90_000) {
                var runs = 0
                while (runs < 10) {
                    val transfer = scheduler.store.get(name) ?: break
                    if (!scheduler.isActive(transfer)) break
                    runs++
                    if (!scheduler.execute(transfer) { }) break
                }
            }
        }
        waitFor("the repository to record the finished download") { item(id)?.status == DownloadStatus.Completed }
        return checkNotNull(item(id))
    }

    @Test
    fun a1_add_link_probes_once_for_name_and_size_then_downloads_and_gets_a_poster() {
        val video = fakeMkv(300_000)
        serve("/dl/get.php", simFile(video, "video/x-matroska", disposition = "attachment; filename=\"Kill.Boksoon.2023.2160p.WEB-DL.mkv\""))
        val link = "${server.base}/dl/get.php?id=7"

        val probe = assertIs<AddLinkProbe.File>(runBlocking { ForkAddLink.probe(link, platformMirrorProbeHttp) })
        assertEquals("Kill.Boksoon.2023.2160p.WEB-DL.mkv", probe.fileName, "the name from Content-Disposition")
        assertEquals(video.size.toLong(), probe.sizeBytes, "the size from Content-Range")
        assertTrue(probe.supportsRange)
        assertEquals(1, server.count("GET", "/dl/get.php"), "one probe request before the download")
        assertEquals("bytes=0-65535", server.requestsTo("GET", "/dl/get.php").single().header("range"))

        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        val result = BrowserDownloadArtwork.start(probe.url, emptyMap(), probe.fileName, null)
        assertTrue(result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Queued, "enqueue answered $result")
        val queued = DownloadsRepository.uiState.value.items.single { it.id !in before }
        assertEquals(link, queued.sourceUrl)
        val done = driveToCompleted(queued.id, queued.fileName)
        val saved = File(java.net.URI(assertNotNull(done.localFileUri)))
        assertTrue(video.contentEquals(saved.readBytes()), "the saved file is the served video, byte for byte")
        waitFor("the poster from the file name") { item(queued.id)?.poster?.endsWith("/kb.jpg") == true }
        assertTrue(asked.any { it.contains("query=Kill Boksoon") }, "looked up by the parsed title: $asked")
    }

    @Test
    fun a2_a_web_page_and_a_missing_file_are_told_apart_and_nothing_is_queued() {
        serve("/view/123") { SimReply(200, "<!doctype html><html><body>Please wait 5 seconds</body></html>", mapOf("Content-Type" to "text/html; charset=utf-8")) }
        serve("/gone.mkv") { SimReply(404, "not found") }
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.size
        assertIs<AddLinkProbe.Page>(runBlocking { ForkAddLink.probe("${server.base}/view/123", platformMirrorProbeHttp) })
        val missing = assertIs<AddLinkProbe.Failed>(runBlocking { ForkAddLink.probe("${server.base}/gone.mkv", platformMirrorProbeHttp) })
        assertEquals("HTTP 404", missing.reason)
        assertEquals(before, DownloadsRepository.uiState.value.items.size, "a probe queues nothing")
    }

    @Test
    fun b1_the_backfill_gives_an_old_record_its_poster_and_leaves_a_plain_name_alone() {
        serve("/old/a.zip", simFile(fakeMkv(20_000), "application/octet-stream"))
        serve("/old/b.mp4", simFile(fakeMkv(20_000), "video/mp4"))
        DownloadsPlatformDownloader.initialize(context)
        // Records as an older version left them: queued from a link, no artwork.
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${server.base}/old/a.zip", emptyMap(), "Kill.Boksoon.2023.2160p.zip")
        DownloadsRepository.enqueueFromUrl("${server.base}/old/b.mp4", emptyMap(), "Holiday video.mp4")
        val old = DownloadsRepository.uiState.value.items.filter { it.id !in before }
        assertEquals(2, old.size)
        assertTrue(old.all { it.poster.isNullOrBlank() }, "no artwork to start with")

        runBlocking {
            withTimeout(60_000) {
                ForkNameArtwork.resolve(
                    items = DownloadsRepository.uiState.value.items,
                    lookup = ForkNameArtwork::posterFor,
                    apply = { id, art -> DownloadsRepository.setArtwork(id, art) },
                    tried = HashSet(),
                )
            }
        }
        val kill = old.first { it.streamTitle.startsWith("Kill.Boksoon") }
        val holiday = old.first { it.streamTitle.startsWith("Holiday") }
        waitFor("the old record's poster") { item(kill.id)?.poster?.endsWith("/kb.jpg") == true }
        assertNull(item(holiday.id)?.poster?.takeIf { it.isNotBlank() }, "a plain name keeps no poster (the frame stands in)")
        assertFalse(asked.any { it.contains("Holiday") }, "a plain name is never sent to the lookup: $asked")
    }
}

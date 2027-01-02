package com.nuvio.app.features.sim.svc

import android.content.Context
import android.os.Looper
import androidx.work.testing.WorkManagerTestInitHelper
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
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

import com.nuvio.app.features.library.buildDownloadedSections
/*
 * Issue 451 item 27 (hotfix 4.5.1), with the app's downloads repository and the Downloaded grid's own builder:
 *  h1: two old records with no artwork (a release name, and a plain title-cased name) show no poster on the grid; the
 *      background pass the repository starts at launch and after a completion gives both their poster without a
 *      restart, and the grid's next build carries it.
 *  h2: a plain name that is no title ("Holiday video") stays without a poster and is never sent to the lookup.
 * The TMDB answers are the lookup's test hook; everything else is the app's code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Hotfix451SimTest {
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
                val q = url.replace("%20", " ").replace("+", " ")
                if (q.contains("query=Kill Boksoon")) {
                    """{"results":[{"id":1,"media_type":"movie","title":"Kill Boksoon","release_date":"2023-03-31","poster_path":"/kb.jpg"}]}"""
                } else if (q.lowercase().contains("query=kingdom of the planet of the apes")) {
                    """{"results":[{"id":2,"media_type":"movie","title":"Kingdom of the Planet of the Apes","release_date":"2024-05-08","poster_path":"/kg.jpg"}]}"""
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
        ForkNameArtwork.gapMs = 400L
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

    private fun gridPosters(): Map<String, String?> =
        buildDownloadedSections(emptyList(), emptyList(), DownloadsRepository.uiState.value.items) { DownloadsRepository.getOfflineMetadata(it) }
            .flatMap { it.items }.associate { it.name to it.poster }

    @Test
    fun h1_old_records_get_their_poster_on_the_grid_without_a_restart() {
        serve("/old/a.mkv", simFile(fakeMkv(20_000), "video/x-matroska"))
        serve("/old/b.mkv", simFile(fakeMkv(20_000), "video/x-matroska"))
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${server.base}/old/a.mkv", emptyMap(), "Kill.Boksoon.2023.2160p.REPACK.NF.WEB-DL.DDP5.1.Atmos.HEVC-xxx.mkv")
        DownloadsRepository.enqueueFromUrl("${server.base}/old/b.mkv", emptyMap(), "Kingdom Of The Planet Of The Apes.mkv")
        val old = DownloadsRepository.uiState.value.items.filter { it.id !in before }
        assertEquals(2, old.size)
        // The artwork of a record is what the grid shows: nothing yet, for both.
        ForkNameArtwork.gapMs = 0
        ForkNameArtwork.schedule(DownloadsRepository.uiState.value.items) { id, art -> DownloadsRepository.setArtwork(id, art) }
        val kill = old.first { it.streamTitle.startsWith("Kill.Boksoon") }
        val kingdom = old.first { it.streamTitle.startsWith("Kingdom") }
        waitFor("both posters on the records") {
            item(kill.id)?.poster?.endsWith("/kb.jpg") == true && item(kingdom.id)?.poster?.endsWith("/kg.jpg") == true
        }
        val grid = gridPosters()
        assertTrue(grid.entries.any { it.key.startsWith("Kill.Boksoon") && it.value?.endsWith("/kb.jpg") == true }, "grid: $grid")
        assertTrue(grid.entries.any { it.key.startsWith("Kingdom") && it.value?.endsWith("/kg.jpg") == true }, "grid: $grid")
    }

    @Test
    fun h2_a_name_that_is_no_title_keeps_no_poster_and_is_not_looked_up() {
        serve("/old/c.mp4", simFile(fakeMkv(20_000), "video/mp4"))
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${server.base}/old/c.mp4", emptyMap(), "Holiday video.mp4")
        val holiday = DownloadsRepository.uiState.value.items.first { it.id !in before }
        runBlocking {
            withTimeout(60_000) {
                ForkNameArtwork.resolve(DownloadsRepository.uiState.value.items, ForkNameArtwork::posterFor, { id, art -> DownloadsRepository.setArtwork(id, art) }, HashSet())
            }
        }
        assertNull(item(holiday.id)?.poster?.takeIf { it.isNotBlank() })
        assertFalse(asked.any { it.contains("Holiday") }, "never sent to the lookup: $asked")
    }

    private val labels = com.nuvio.app.features.downloads.ForkOwnSource.Labels("Downloaded", "Direct link", "Downloading")

    private fun ownRows(metaId: String, videoId: String = metaId) =
        com.nuvio.app.features.downloads.ForkOwnSource.streams(
            DownloadsRepository.uiState.value.items, metaId, videoId, null, null, "movie", labels,
            localUriOf = { DownloadsRepository.playableLocalFileUri(it) },
        )

    @Test
    fun h3_a_url_download_shows_its_row_and_deleting_it_removes_the_row() {
        serve("/own/a.mkv", simFile(fakeMkv(20_000), "video/x-matroska"))
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${server.base}/own/a.mkv", emptyMap(), "Avengers-Doomsday.2026.4K-2160p.WEBRip.mkv")
        val added = DownloadsRepository.uiState.value.items.first { it.id !in before }
        assertTrue(ownRows(added.parentMetaId).any { it.url == "${server.base}/own/a.mkv" }, "the link row is listed at once: ${ownRows(added.parentMetaId)}")
        val done = driveToCompleted(added.id, added.fileName)
        val rows = ownRows(done.parentMetaId)
        assertTrue(rows.any { it.url?.startsWith("file:") == true || it.url?.startsWith("content:") == true }, "the finished file plays locally: ${rows.map { it.url }}")
        assertTrue(rows.any { it.url == "${server.base}/own/a.mkv" }, "and the link stays")
        DownloadsRepository.cancelDownloads(listOf(added.id))
        waitFor("the record to be gone") { item(added.id) == null }
        assertTrue(ownRows(added.parentMetaId).isEmpty(), "deleted: no row")
    }

    @Test
    fun h4_a_matched_download_opens_the_real_title_with_its_row_on_top() {
        serve("/own/b.mkv", simFile(fakeMkv(20_000), "video/x-matroska"))
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${server.base}/own/b.mkv", emptyMap(), "Kill.Boksoon.2023.2160p.REPACK.NF.WEB-DL.DDP5.1.Atmos.HEVC-xxx.mkv")
        val added = DownloadsRepository.uiState.value.items.first { it.id !in before }
        ForkNameArtwork.gapMs = 0
        ForkNameArtwork.schedule(DownloadsRepository.uiState.value.items) { id, art -> DownloadsRepository.setArtwork(id, art) }
        waitFor("the record tied to its title") { item(added.id)?.linkedMetaId == "tt0000001" }
        val target = com.nuvio.app.features.downloads.ForkOwnSource.target(checkNotNull(item(added.id)))
        assertEquals("tt0000001", target.metaId, "details opens the real title")
        assertEquals("movie", target.type)
        assertEquals("Kill Boksoon", target.title)
        assertTrue(ownRows("tt0000001").any { it.url == "${server.base}/own/b.mkv" }, "its row is on the real title's page: ${ownRows("tt0000001")}")
    }
}

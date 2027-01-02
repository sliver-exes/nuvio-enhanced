package com.nuvio.app.features.sim.svc

import android.content.Context
import android.os.Looper
import com.nuvio.app.features.archive.ArchiveBackground
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveJobStore
import com.nuvio.app.features.archive.PersistedArchiveJob
import com.nuvio.app.features.archive.ArchiveJobs
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.peekVideoPlan
import com.nuvio.app.features.archive.ArchiveSettings
import com.nuvio.app.features.browser.BrowserDownloadArtwork
import com.nuvio.app.features.browser.WebTitleContext
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.BrowserMirrorState
import com.nuvio.app.features.browser.BrowserPlayRequests
import com.nuvio.app.features.browser.MirrorActions
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.buildUrlDownloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.buildDownloadedSections
import com.nuvio.app.features.player.PlaybackNetworkState
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.webresolver.WebResolverCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * Issue 450 item 21, a download started from a web page shows its poster while the zip is still coming down.
 * p1: a page opened from a title's stream (title context) offers a zip link; Download queues the real record with the
 *     title's poster from the first moment (status not Completed, the zip not yet transferred).
 * p2: the standalone browser (no context): the record is queued bare, then gets its poster from the file name
 *     (Kill.Boksoon.2023...) while it is still downloading.
 * Real controller, probe client and DownloadsRepository against a local fake page; the TMDB lookup is the file-name seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PosterDownloadSimTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var page: SimServer
    private lateinit var context: Context
    private val defaultNameLookup = BrowserDownloadArtwork.nameLookup

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        page = SimServer("127.0.0.1")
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
        BrowserDownloadArtwork.nameLookup = defaultNameLookup
        for (name in listOf("downloadScheduler", "appContext")) {
            runCatching {
                DownloadsPlatformDownloader::class.java.getDeclaredField(name).apply { isAccessible = true }.set(DownloadsPlatformDownloader, null)
            }
        }
        if (::page.isInitialized) page.close()
        PlaybackNetworkState.release()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun servePage() {
        val zip = storedZip("film.mkv", fakeMkv(150_000))
        val reply = simFile(zip, "application/zip", ranges = false, disposition = "attachment; filename=\"Kill.Boksoon.2023.2160p.zip\"")
        page.on("GET", "/post") { SimReply.html("""<html><body><a href="/files/Kill.Boksoon.2023.2160p.zip">Download</a></body></html>""") }
        page.on("GET", "/files/Kill.Boksoon.2023.2160p.zip", reply)
        page.on("HEAD", "/files/Kill.Boksoon.2023.2160p.zip", reply)
    }

    private fun controller(title: WebTitleContext?) = BrowserMirrorController(
        scope = CoroutineScope(Dispatchers.Default),
        http = platformMirrorProbeHttp,
        actions = MirrorActions(profileId = { 1 }),
        titleContext = title,
        hiddenTier = null,
    )

    private fun downloadZip(controller: BrowserMirrorController): DownloadItem {
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        controller.onCapture(WebResolverCapture("${page.base}/files/Kill.Boksoon.2023.2160p.zip", emptyMap(), fileName = "Kill.Boksoon.2023.2160p.zip"))
        waitFor("probing to end") { controller.state.value.sheetOpen && !controller.state.value.probing }
        controller.download(controller.state.value.files.single())
        waitFor("the record") { DownloadsRepository.uiState.value.items.any { it.id !in before } }
        return DownloadsRepository.uiState.value.items.first { it.id !in before }
    }

    private fun current(id: String) = DownloadsRepository.uiState.value.items.first { it.id == id }

    @Test
    fun p1_a_page_opened_from_a_title_queues_the_zip_with_the_titles_poster_at_once() {
        servePage()
        val title = WebTitleContext(metaId = "tt1", metaType = "movie", title = "Kill Boksoon", poster = "https://img/title-poster.jpg")
        val queued = downloadZip(controller(title))
        assertEquals("https://img/title-poster.jpg", queued.poster, "the poster is on the record from the start")
        val now = current(queued.id)
        assertTrue(now.status != DownloadStatus.Completed, "the zip is still downloading: ${now.status}")
        assertEquals("https://img/title-poster.jpg", now.poster)
    }

    @Test
    fun p2_a_standalone_download_gets_its_poster_from_the_file_name_while_it_downloads() {
        servePage()
        BrowserDownloadArtwork.nameLookup = { name -> if (name.startsWith("Kill.Boksoon.2023")) "https://img/kb.jpg" else null }
        val queued = downloadZip(controller(null))
        waitFor("the poster from the file name") { current(queued.id).poster == "https://img/kb.jpg" }
        assertTrue(current(queued.id).status != DownloadStatus.Completed, "still downloading: ${current(queued.id).status}")
    }
}

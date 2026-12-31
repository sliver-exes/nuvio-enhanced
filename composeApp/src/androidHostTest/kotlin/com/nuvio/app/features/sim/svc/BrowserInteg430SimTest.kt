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
 * Release 4.3.0 integration of the in-app browser, end to end against local servers:
 *  e1: a capture reaches the controller, the sheet lists only the file that really answers, and Play hands the verified
 *      URL and headers to BrowserPlayRequests.handler (the hook MainAppContent sets). A 403 mirror is never offered.
 *  e2: the real DownloadsRepository.enqueueFromUrl runs a download through the real scheduler to a finished DownloadItem.
 *  e3: a zip (server without Range, so it stays a zip) is unpacked by ArchiveAutoExtract.afterDownload, which the
 *      repository calls when the download completes.
 *  e4: how those items show in Downloads > Downloaded: title from the file name, a file-type label (no "Unknown").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserInteg430SimTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var page: SimServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        // ArchiveJobs.start schedules a background worker; a JVM that ran other WorkManager tests left it uninitialised
        // ("WorkManager is not initialized properly", seen in Check run 52965043109).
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
        BrowserPlayRequests.handler = null
        // DownloadsPlatformDownloader keeps one scheduler for the process; the next test's Context must get its own
        // (a stale one reads the free space of a directory that is gone: "0.0 GB is free").
        for (name in listOf("downloadScheduler", "appContext")) {
            runCatching {
                DownloadsPlatformDownloader::class.java.getDeclaredField(name).apply { isAccessible = true }.set(DownloadsPlatformDownloader, null)
            }.onFailure { throw AssertionError("could not reset $name", it) }
        }
        if (::page.isInitialized) page.close()
        PlaybackNetworkState.release()
    }

    private fun serve(path: String, handler: (SimRequest) -> SimReply) {
        page.on("GET", path, handler)
        page.on("HEAD", path, handler)
    }

    private fun waitFor(what: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue(condition(), "timed out waiting for $what")
    }

    private fun controller() = BrowserMirrorController(
        scope = CoroutineScope(Dispatchers.Default),
        http = platformMirrorProbeHttp,
        actions = MirrorActions(
            download = { _, _, _ -> DownloadEnqueueResult.Started },
            profileId = { 1 },
        ),
        hiddenTier = null,
    )

    private fun BrowserMirrorController.probed(): BrowserMirrorState {
        waitFor("probing to end") { state.value.sheetOpen && !state.value.probing }
        return state.value
    }

    // e1
    @Test
    fun e1_capture_to_sheet_to_play_offers_only_the_working_file_and_hands_over_url_and_headers() {
        val video = fakeMp4(8192)
        serve("/dead/a.mp4") { SimReply(403, "denied") }
        serve("/good/movie.mp4", simFile(video, "video/mp4", cookie = "sid=1", referer = "${page.base}/post"))
        val handed = ArrayList<PlayerLaunch>()
        BrowserPlayRequests.handler = { handed += it }
        val controller = controller()
        controller.onCapture(WebResolverCapture("${page.base}/dead/a.mp4", mapOf("Cookie" to "sid=1", "Referer" to "${page.base}/post")))
        controller.onCapture(
            WebResolverCapture(
                "${page.base}/good/movie.mp4",
                mapOf("Cookie" to "sid=1", "Referer" to "${page.base}/post"),
                sizeBytes = video.size.toLong(),
                fileName = "movie.mp4",
            ),
        )
        val state = controller.probed()
        assertEquals(1, state.files.size, "only the working file is offered: ${state.mirrors.map { it.url }}")
        assertFalse(state.mirrors.any { it.url.endsWith("/dead/a.mp4") }, "the 403 mirror is never listed")
        assertFalse(state.noneFound)
        val file = state.files.single()
        assertEquals("${page.base}/good/movie.mp4", file.url)
        controller.play(file)
        waitFor("the player hand-off") { handed.isNotEmpty() }
        val launch = handed.single()
        assertEquals("${page.base}/good/movie.mp4", launch.sourceUrl)
        assertEquals("sid=1", launch.sourceHeaders["Cookie"])
        assertEquals("${page.base}/post", launch.sourceHeaders["Referer"])
        assertEquals("movie", launch.title)
    }

    // e1b
    @Test
    fun e1b_when_every_mirror_is_a_403_nothing_is_offered_and_the_player_is_not_called() {
        serve("/dead/a.mp4") { SimReply(403, "denied") }
        serve("/dead/b.mp4") { SimReply(403, "denied") }
        val handed = ArrayList<PlayerLaunch>()
        BrowserPlayRequests.handler = { handed += it }
        val controller = controller()
        controller.onCapture(WebResolverCapture("${page.base}/dead/a.mp4", emptyMap()))
        controller.onCapture(WebResolverCapture("${page.base}/dead/b.mp4", emptyMap()))
        val state = controller.probed()
        assertTrue(state.noneFound, "the sheet says: no working link found")
        assertTrue(state.mirrors.isEmpty())
        assertTrue(handed.isEmpty())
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
        val timeoutState = {
            val record = scheduler.store.get(name)
            "item=${item(id)?.status} err=${item(id)?.errorMessage}; scheduler record=${record?.item?.status} err=${record?.item?.errorMessage}; " +
                "requests=${page.requests.map { "${it.method} ${it.path}" }}"
        }
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline && item(id)?.status != DownloadStatus.Completed) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertEquals(DownloadStatus.Completed, item(id)?.status, "the repository did not record the finished download: ${timeoutState()}")
        return checkNotNull(item(id))
    }

    // e2
    @Test
    fun e2_enqueue_from_url_runs_through_the_real_scheduler_to_a_finished_item() {
        val video = fakeMkv(200_000)
        serve("/files/clip.mkv", simFile(video, "video/x-matroska", cookie = "sid=9", referer = "${page.base}/post"))
        DownloadsPlatformDownloader.initialize(context)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        val result = DownloadsRepository.enqueueFromUrl(
            "${page.base}/files/clip.mkv",
            mapOf("Cookie" to "sid=9", "Referer" to "${page.base}/post"),
            "Clip.Name.mkv",
        )
        assertTrue(result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Queued, "enqueue answered $result")
        val queued = DownloadsRepository.uiState.value.items.single { it.id !in before }
        assertEquals("Clip.Name", queued.title)
        val done = driveToCompleted(queued.id, queued.fileName)
        assertEquals(queued.id, done.id)
        assertEquals(DownloadStatus.Completed, done.status, done.errorMessage)
        val saved = File(java.net.URI(assertNotNull(done.localFileUri)))
        assertTrue(video.contentEquals(saved.readBytes()), "the saved file is the served video, byte for byte")
        page.requests.filter { it.method == "GET" && it.path == "/files/clip.mkv" }.forEach { request ->
            assertEquals("sid=9", request.header("cookie"))
            assertEquals("${page.base}/post", request.header("referer"))
        }
        // e4 on the finished record.
        assertDownloadedShowsFileName(done, "Clip.Name", "MKV")
    }

    // e3
    @Test
    fun e3_a_finished_zip_is_unpacked_by_archive_auto_extract_after_download() {
        val video = fakeMkv(150_000)
        val zip = storedZip("film.mkv", video)
        // No Range support: the scheduler cannot unpack in flight, so the file finishes as a zip.
        serve("/dl/get.php", simFile(zip, "application/octet-stream", ranges = false, disposition = "attachment; filename=\"Pack.Name.zip\""))
        DownloadsPlatformDownloader.initialize(context)
        // The setting is process-wide state another test may have left off; the app's default is on.
        ArchiveSettings.setAutoExtract(true)
        val before = DownloadsRepository.uiState.value.items.map { it.id }.toSet()
        DownloadsRepository.enqueueFromUrl("${page.base}/dl/get.php?f=1", emptyMap(), "Pack.Name.zip")
        val queued = DownloadsRepository.uiState.value.items.single { it.id !in before }
        val done = driveToCompleted(queued.id, queued.fileName)
        val zipName = File(java.net.URI(assertNotNull(done.localFileUri))).name
        // afterDownload runs on its own scope; while it unpacks, the list shows the item as Downloading (DownloadExtraction.kt:15),
        // and when it ends the record points at the video.
        val sniff = {
            val uri = item(queued.id)?.localFileUri.orEmpty()
            val head = runCatching { ArchivePlatform.readHead(uri, 8192) }.getOrNull()
            val source = runCatching { ArchivePlatform.openLocalSource(uri) }.getOrNull()
            val plan = source?.let { runCatching { peekVideoPlan(it) }.also { _ -> runCatching { it.close() } } }
            "fileName='${runCatching { ArchivePlatform.fileName(uri) }.getOrNull()}' headBytes=${head?.size} extractor=${head?.let { ArchiveExtractors.forHeader(it)?.format }} " +
                "source=${source != null} plan=${plan?.let { it.exceptionOrNull() ?: it.getOrNull() }}"
        }
        val where = {
            val now = item(queued.id)
            "item status=${now?.status} uri=${now?.localFileUri} file=${now?.fileName} err=${now?.errorMessage}; " +
                "sniff: ${sniff()}; scheduleBackground=${runCatching { ArchiveBackground.schedule() }.exceptionOrNull()}; " +
                "jobStoreAdd=${runCatching { ArchiveJobStore.add(PersistedArchiveJob("diag", "diag", "file:///none", 0, profileId = 1)) }.exceptionOrNull()}; " +
                "sniff2: ${sniff()}; archive job=${ArchiveJobs.states.value[queued.id]}; settings=${ArchiveSettings.current()}; " +
                "zip was $zipName; directory=${DownloadsPlatformDownloader.scheduler(context).directory.list()?.toList()}"
        }
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            val now = item(queued.id)
            if (now?.status == DownloadStatus.Completed && now.localFileUri?.substringBefore('?')?.endsWith(".mkv") == true) break
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        val final = assertNotNull(item(queued.id))
        assertEquals(DownloadStatus.Completed, final.status, "ArchiveAutoExtract did not finish: ${where()}")
        assertTrue(final.localFileUri.orEmpty().substringBefore('?').endsWith(".mkv"), "the item still points at the archive: ${where()}")
        val extracted = File(java.net.URI(assertNotNull(final.localFileUri)))
        assertTrue(video.contentEquals(extracted.readBytes()), "extracted video (from $zipName) equals the zip's video")
        assertDownloadedShowsFileName(final, "Pack.Name", "MKV")
    }

    // e4
    @Test
    fun e4_downloaded_grid_names_a_browser_download_from_its_file_and_labels_its_type() {
        val queued = buildUrlDownloadItem("sim-e4", "${page.base}/x/get.php?id=3", emptyMap(), "My.Movie.2024.mp4", now = 5L)
        val done = queued.copy(status = DownloadStatus.Completed, localFileUri = "file:///data/My.Movie.2024.mp4")
        assertDownloadedShowsFileName(done, "My.Movie.2024", "MP4")
        val sectionsWithoutExtension = buildDownloadedSections(emptyList(), emptyList(), listOf(queued.copy(status = DownloadStatus.Completed, localFileUri = null, fileName = "download")), { null })
        val entry = sectionsWithoutExtension.single().items.single()
        assertTrue(entry.name.isNotBlank(), "a name is always shown")
        assertTrue(entry.releaseInfo.isNullOrBlank(), "no extension: no label made up")
    }

    private fun assertDownloadedShowsFileName(item: DownloadItem, title: String, typeLabel: String) {
        val sections = buildDownloadedSections(emptyList(), emptyList(), listOf(item), { null })
        val entry: LibraryItem = sections.single().items.single()
        assertEquals(title, entry.name, "the card is titled from the file name")
        assertTrue(entry.id.startsWith("browser:"))
        assertEquals(typeLabel, entry.releaseInfo, "the card's second line is the file type, not Unknown")
        assertFalse(entry.name.equals("Unknown", ignoreCase = true) || entry.name.isBlank())
    }
}

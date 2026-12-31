package com.nuvio.app.features.sim.svc

import android.content.Context
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntryFetch
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveServers
import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.SegmentSource
import com.nuvio.app.features.archive.peekZip
import com.nuvio.app.features.browser.MirrorKind
import com.nuvio.app.features.browser.ProbedMirror
import com.nuvio.app.features.browser.platformMirrorProbeHttp
import com.nuvio.app.features.browser.probeAllCandidates
import com.nuvio.app.features.downloads.AndroidDownloadScheduler
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.buildUrlDownloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.player.PlaybackNetworkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * The browser's archive hand-offs with the Android download stack (Robolectric supplies the Context):
 *  b7: Play on an archive: the link is streamed over HTTP Range through the real ArchiveStreamGate.proxied, with the
 *      cookie and Referer the mirror was probed with and the Content-Disposition name as the hint.
 *  b8: Download: buildUrlDownloadItem (what DownloadsRepository.enqueueFromUrl queues) runs through the real
 *      AndroidDownloadScheduler against the server, then the zip's video is extracted with the real extractor.
 * Not driven: DownloadsRepository itself and ArchiveAutoExtract.afterDownload (they need the UI scope and the profile storage).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserMirrorSimArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var page: SimServer
    private lateinit var cdn: SimServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        registerAmpleStorage(context)
        DownloadsSettingsStorage.initialize(context)
        page = SimServer("127.0.0.1")
        cdn = SimServer("127.0.0.2")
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
        if (::page.isInitialized) page.close()
        if (::cdn.isInitialized) cdn.close()
        PlaybackNetworkState.release()
    }

    private val video = fakeMkv(300_000)

    private fun probe(urls: List<String>, pageUrl: String, cookie: String?): List<ProbedMirror> = runBlocking {
        withTimeout(60_000) {
            probeAllCandidates(
                candidates = urls, pageHeaders = emptyMap(), pageUrl = pageUrl, cookieFor = { cookie },
                userAgent = "SimBrowser/1.0", http = platformMirrorProbeHttp,
            )
        }
    }

    // 7 (needs the Android download client: Robolectric)
    @Test
    fun b7_a_zip_streams_over_http_through_proxied_with_the_cookie_and_referer() {
        val pageUrl = "${page.base}/post"
        val zip = storedZip("film.mkv", video)
        val handler = simFile(zip, "application/octet-stream", cookie = "sid=zz", referer = pageUrl, disposition = "attachment; filename=\"pack.zip\"")
        cdn.on("GET", "/get.php", handler)
        cdn.on("HEAD", "/get.php", handler)
        val url = "${cdn.base}/get.php?f=9"
        val mirror = probe(listOf(url), pageUrl, "sid=zz").single()
        assertTrue(mirror.alive && mirror.kind == MirrorKind.Archive && mirror.supportsRange, mirror.deadReason)
        cdn.requests.clear()
        val served = runBlocking { withTimeout(60_000) { ArchiveStreamGate.proxied(mirror.url, mirror.headers, mirror.fileName) } }
        val loopback = assertNotNull(served, "the zip of one video is served from a loopback address")
        try {
            val head = fetch(loopback, "bytes=0-99")
            assertEquals(206, head.first)
            assertTrue(video.copyOfRange(0, 100).contentEquals(head.second), "the first bytes are the video's, not the zip's")
            val mid = fetch(loopback, "bytes=150000-150999")
            assertTrue(video.copyOfRange(150_000, 151_000).contentEquals(mid.second), "a seek reads the right bytes")
            assertTrue(cdn.requests.isNotEmpty())
            cdn.requests.forEach { request ->
                assertEquals("sid=zz", request.header("cookie"), "${request.method} ${request.path} carries the cookie")
                assertEquals(pageUrl, request.header("referer"))
            }
            assertTrue(cdn.requests.any { it.header("range") != null }, "read by Range, nothing downloaded whole")
        } finally {
            ArchiveServers.release(loopback)
        }
    }


    // 8
    @Test
    fun b8_enqueue_from_url_downloads_with_the_mirror_headers_then_the_zip_is_extracted() {
        val pageUrl = "${page.base}/post"
        val zip = storedZip("film.mkv", video)
        val handler = simFile(zip, "application/octet-stream", cookie = "sid=dd", referer = pageUrl, disposition = "attachment; filename=\"Pack.Name.zip\"")
        cdn.on("GET", "/get.php", handler)
        cdn.on("HEAD", "/get.php", handler)
        val mirror = probe(listOf("${cdn.base}/get.php?f=5"), pageUrl, "sid=dd").single()
        assertTrue(mirror.alive && mirror.kind == MirrorKind.Archive, mirror.deadReason)

        val item = buildUrlDownloadItem("sim-b8", mirror.url, mirror.headers, mirror.fileName, now = 1L)
            .copy(status = DownloadStatus.Downloading)
        assertEquals("Pack.Name", item.title)
        assertTrue(item.fileName.endsWith(".zip"), item.fileName)
        assertEquals("sid=dd", item.sourceHeaders["Cookie"])
        cdn.requests.clear()
        val s = AndroidDownloadScheduler(context)
        s.store.begin(item)
        runBlocking {
            withTimeout(90_000) {
                var runs = 0
                while (runs < 10) {
                    val transfer = s.store.get(item.fileName) ?: break
                    if (!s.isActive(transfer)) break
                    runs++
                    if (!s.execute(transfer) { }) break
                }
            }
        }
        val record = assertNotNull(s.store.get(item.fileName))
        assertEquals(DownloadStatus.Completed, record.item.status, record.item.errorMessage)
        val archiveUri = assertNotNull(record.item.localFileUri, "no localFileUri on the completed record")
        val saved = File(java.net.URI(archiveUri))
        assertTrue(saved.isFile, "completed file missing: $archiveUri; directory holds ${s.directory.list()?.toList()}")
        cdn.requests.filter { it.method == "GET" }.forEach { request ->
            assertEquals("sid=dd", request.header("cookie"), "the download sends the mirror's cookie")
            assertEquals(pageUrl, request.header("referer"))
        }
        // The scheduler unpacks a zip of one video while it downloads and saves the video under its own name
        // (AndroidDownloadScheduler.kt:355); a zip it could not unpack stays a zip and the extractor runs on it.
        if (saved.name.endsWith(".zip")) {
            assertTrue(zip.contentEquals(saved.readBytes()), "the downloaded file is the zip, byte for byte")
            val source = assertNotNull(ArchivePlatform.openLocalSource(archiveUri))
            try {
                val plan = assertNotNull(peekZip(source).video, "the zip holds one video")
                val output = assertNotNull(ArchivePlatform.createOutput(archiveUri, "extracted.mkv"))
                val outcome = ArchiveEntryFetch.run(
                    source = source, location = SegmentSource.LocalFile(archiveUri), displayName = item.fileName, plan = plan,
                    output = output, cancel = ArchiveCancel.Never, onProgress = { },
                )
                val success = outcome.result as? ExtractResult.Success ?: error("extract failed: ${outcome.result}")
                assertTrue(success.crcChecked)
                output.commit()
            } finally {
                source.close()
            }
            assertTrue(video.contentEquals(File(saved.parentFile, "extracted.mkv").readBytes()), "the extracted video is the original")
        } else {
            assertTrue(saved.name.endsWith(".mkv"), "unpacked while downloading: ${saved.name}")
            assertTrue(video.contentEquals(saved.readBytes()), "the saved video is the zip's video, byte for byte")
        }
    }

    private fun fetch(url: String, range: String): Pair<Int, ByteArray> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Range", range)
            connection.connectTimeout = 30_000
            connection.readTimeout = 30_000
            return connection.responseCode to connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}

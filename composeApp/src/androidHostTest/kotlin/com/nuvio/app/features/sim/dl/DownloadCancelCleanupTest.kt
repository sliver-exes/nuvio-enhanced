package com.nuvio.app.features.sim.dl

import android.content.Context
import com.nuvio.app.features.downloads.AndroidDownloadScheduler
import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.registerAmpleStorage
import com.nuvio.app.features.player.PlaybackNetworkState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deleting a download that is running (several connections at once) cancels its transfer cleanly: no record, no partial file,
 * no saved range map, and no connection left open on the server. Runs in Check and in the sim (no fixtures needed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadCancelCleanupTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: SimServer
    private lateinit var context: Context

    @Before
    fun setUp() {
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
        server.close()
        PlaybackNetworkState.release()
    }

    private fun liveServerConnections() = Thread.getAllStackTraces().keys.count { it.name == "sim-http-conn" && it.isAlive }

    @Test
    fun deletingARunningSegmentedDownloadLeavesNoFilesConnectionsOrRecord() {
        // 200 MB is segmented by the real thresholds (50 MB and 20 MB parts): several connections run at once.
        val content = PatternContent(200L * 1024 * 1024)
        val route = server.route("/big.mkv", content) { bytesPerSecond = 1_000_000 }
        val s = AndroidDownloadScheduler(context)
        val transfer = s.store.begin(downloadItem(server.url("/big.mkv"), "big").copy(fileName = "big.mkv"))
        val part = File(s.directory, "big.mkv.part")
        runBlocking {
            withTimeout(60_000) {
                val run = async(Dispatchers.Default) { s.execute(transfer) { } }
                assertTrue(waitUntil(40_000) { part.length() > 1_000_000L && route.log.size >= 3 }, "the transfer never got going")
                assertTrue(liveServerConnections() >= 2, "several connections are open while it runs")
                // The repository's delete of a running item: the record, the transfer and the files go.
                s.remove("big.mkv")
                run.cancelAndJoin()
            }
        }
        assertNull(s.store.get("big.mkv"), "the record, with its range map, is gone")
        assertTrue(waitUntil(10_000) { !part.exists() }, "the partial file is removed")
        assertFalse(File(s.directory, "big.mkv").exists())
        assertTrue(waitUntil(10_000) { liveServerConnections() == 0 }, "every connection was closed (${liveServerConnections()} left)")
        val before = route.log.size
        Thread.sleep(1_000)
        assertEquals(before, route.log.size, "nothing asks the server again")
        assertEquals(emptyList(), s.directory.list()?.filter { it.startsWith("big.mkv") }.orEmpty(), "no file of it is left")
    }
}

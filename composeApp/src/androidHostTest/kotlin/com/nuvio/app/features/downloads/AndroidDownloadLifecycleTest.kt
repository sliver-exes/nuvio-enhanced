package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class AndroidDownloadLifecycleTest {
    @Before
    fun ampleStorage() = registerAmpleStorage(RuntimeEnvironment.getApplication())

    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun scheduledDownloadsArePersistedUserInitiatedTransfers() {
        val context = RuntimeEnvironment.getApplication()
        val scheduler = AndroidDownloadScheduler(context)
        val transfer = AndroidDownloadStore(temporary.newFolder()).begin(downloadItem())

        val job = scheduler.buildJob(transfer)

        assertTrue(job.isUserInitiated)
        assertTrue(job.isPersisted)
        assertNotNull(job.requiredNetwork)
        assertEquals(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), job.estimatedNetworkDownloadBytes)
        assertEquals(transfer.generation, job.extras.getString(AndroidDownloadScheduler.GENERATION))
        assertEquals(transfer.item.fileName, job.extras.getString(AndroidDownloadScheduler.FILE_NAME))
        assertEquals(DownloadsTransferJobService::class.java.name, job.service.className)
        assertEquals(2, job.extras.size())
    }

    @Test
    fun transferStateAndCredentialsSurviveProcessRecreation() {
        val directory = temporary.newFolder()
        val store = AndroidDownloadStore(directory)
        val transfer = store.begin(downloadItem())
        store.update(transfer.item.fileName, transfer.generation) {
            it.copy(validator = "\"v1\"", item = it.item.copy(downloadedBytes = 12L, totalBytes = 100L))
        }

        val restored = assertNotNull(AndroidDownloadStore(directory).get(transfer.item.fileName))

        assertEquals(DownloadStatus.Downloading, restored.item.status)
        assertEquals(12L, restored.item.downloadedBytes)
        assertEquals(transfer.item.sourceHeaders, restored.item.sourceHeaders)
        assertEquals("\"v1\"", restored.validator)
        assertEquals(transfer.generation, restored.generation)
        assertEquals(transfer.jobId, restored.jobId)
    }

    @Test
    fun failedStateIsKeptWhenTheRecordCannotBeWritten() {
        val directory = temporary.newFolder()
        val store = AndroidDownloadStore(directory)
        val transfer = store.begin(downloadItem())
        // A directory that can no longer be written stands in for a full volume.
        directory.deleteRecursively()
        assertTrue(directory.createNewFile())

        val failed = store.updateBestEffort(transfer.item.fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Failed, errorMessage = "No space left"))
        }

        assertEquals(DownloadStatus.Failed, failed?.item?.status)
        assertEquals(DownloadStatus.Failed, store.get(transfer.item.fileName)?.item?.status)
    }

    @Test
    fun missingSystemJobIsRescheduledWhileDownloading() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "stopped.mkv"))

        assertEquals(DownloadStatus.Downloading, scheduler.restore(transfer.item).status)
    }

    @Test
    fun staleWorkerCannotOverwriteAResumedTransfer() {
        val store = AndroidDownloadStore(temporary.newFolder())
        val first = store.begin(downloadItem())
        store.update(first.item.fileName, first.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Paused)) }
        val resumed = store.begin(first.item)

        store.update(first.item.fileName, first.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Failed)) }

        assertNotEquals(first.generation, resumed.generation)
        assertEquals(resumed, store.get(first.item.fileName))
    }

    @Test
    fun backgroundExecutionDoesNotNeedRepositoryOrActivityCallbacks(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("complete video"))
            val scheduler = AndroidDownloadScheduler(context)
            val item = downloadItem(server.url("/video").toString(), "background").copy(fileName = "background.mkv")
            val transfer = scheduler.store.begin(item)

            assertFalse(scheduler.execute(transfer) { })

            val recreated = AndroidDownloadScheduler(context)
            val restored = recreated.restore(item)
            assertEquals(DownloadStatus.Completed, restored.status)
            assertEquals("complete video", File(recreated.directory, item.fileName).readText())
            assertEquals(14L, restored.downloadedBytes)
            assertNotNull(restored.localFileUri)
        }
    }

    @Test
    fun pausedTransferIsNotRestartedBySystemRedelivery(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scheduler = AndroidDownloadScheduler(context)
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "paused.mkv"))
        scheduler.store.update(transfer.item.fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Paused))
        }

        assertFalse(scheduler.execute(transfer) { error("Paused download must not transfer data") })
        assertEquals(DownloadStatus.Paused, scheduler.restore(transfer.item).status)
    }

    @Test
    fun completedRenameIsRecoveredAfterProcessDeathBeforeStateCommit(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "finalized.mkv"))
        scheduler.directory.mkdirs()
        File(scheduler.directory, transfer.item.fileName).writeText("final data")

        assertFalse(scheduler.execute(transfer) { })

        assertEquals(DownloadStatus.Completed, scheduler.store.get(transfer.item.fileName)?.item?.status)
        assertEquals(10L, scheduler.store.get(transfer.item.fileName)?.item?.downloadedBytes)
    }

    @Test
    fun finishedTransferWhoseFileExistsIsNotStartedAgain() {
        val store = AndroidDownloadStore(temporary.newFolder())
        val first = store.begin(downloadItem())
        store.update(first.item.fileName, first.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Completed, localFileUri = "file:///done/video.mkv"))
        }

        val kept = store.begin(first.item, completedFileExists = { true })
        assertEquals(first.generation, kept.generation)
        assertEquals(DownloadStatus.Completed, kept.item.status)

        val restarted = store.begin(first.item, completedFileExists = { false })
        assertNotEquals(first.generation, restarted.generation)
        assertEquals(DownloadStatus.Downloading, restarted.item.status)
    }

    @Test
    fun lostFolderGrantStopsTheDownloadInsteadOfMovingItToAppStorage() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "lost.mkv"), "content://com.example.documents/tree/sd")

        runBlocking { scheduler.execute(transfer) { } }

        val stopped = assertNotNull(scheduler.store.get("lost.mkv"))
        assertEquals(DownloadStatus.Paused, stopped.item.status)
        assertTrue(stopped.item.id in DownloadFolderWait.waiting.value)
        assertFalse(File(scheduler.directory, "lost.mkv.part").exists())
    }

    @Test
    fun sweepRemovesOnlyFilesNoDownloadOwns() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        scheduler.directory.mkdirs()
        val gone = downloadItem(id = "gone").copy(fileName = "gone.mkv")
        val kept = downloadItem(id = "kept").copy(fileName = "kept.mkv")
        scheduler.store.begin(gone)
        scheduler.store.begin(kept)
        val finished = File(scheduler.directory, "done.mkv").apply { writeText("video") }
        val files = listOf("gone.mkv.part", "orphan.mkv.part", "kept.mkv.part").map { File(scheduler.directory, it).apply { writeText("x") } }

        val anHourLater = System.currentTimeMillis() + 3_600_000L
        scheduler.sweepOrphans(listOf(kept), nowMs = anHourLater)

        assertEquals(null, scheduler.store.get("gone.mkv"))
        assertNotNull(scheduler.store.get("kept.mkv"))
        assertFalse(files[0].exists())
        assertFalse(files[1].exists())
        assertTrue(files[2].exists())
        assertTrue(finished.exists())
    }

    @Test
    fun sweepKeepsNewFilesAndTheFileAReDownloadReplaces() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        scheduler.directory.mkdirs()
        val old = downloadItem(id = "old").copy(fileName = "old.mkv")
        val fresh = downloadItem(id = "fresh").copy(fileName = "fresh.mkv", updatedAtEpochMs = System.currentTimeMillis())
        val replacing = downloadItem(id = "new").copy(fileName = "new.mkv", replaces = old)
        scheduler.store.begin(old)
        scheduler.store.begin(fresh)
        val freshPart = File(scheduler.directory, "fresh.mkv.part").apply { writeText("x") }
        val oldPart = File(scheduler.directory, "old.mkv.part").apply { writeText("x") }
        val anHourLater = System.currentTimeMillis() + 3_600_000L

        // Created just now: inside the grace period, nothing goes.
        scheduler.sweepOrphans(listOf(replacing), nowMs = System.currentTimeMillis())
        assertNotNull(scheduler.store.get("fresh.mkv"))
        assertTrue(freshPart.exists())

        // Long after: the record of the replaced download is still owned (by `replaces`), the unowned one goes.
        scheduler.sweepOrphans(listOf(replacing), nowMs = anHourLater)
        assertNotNull(scheduler.store.get("old.mkv"))
        assertTrue(oldPart.exists())
        assertEquals(null, scheduler.store.get("fresh.mkv"))
        assertFalse(freshPart.exists())
    }

    @Test
    fun segmentDropShowsWaitingForNetworkUntilTheNextByte() {
        val mark = DropWaitMark("seg-item")
        mark.progressed()
        assertFalse("seg-item" in DownloadNetworkWait.waiting.value)
        mark.dropped()
        assertTrue("seg-item" in DownloadNetworkWait.waiting.value)
        mark.progressed()
        assertFalse("seg-item" in DownloadNetworkWait.waiting.value)
    }
}

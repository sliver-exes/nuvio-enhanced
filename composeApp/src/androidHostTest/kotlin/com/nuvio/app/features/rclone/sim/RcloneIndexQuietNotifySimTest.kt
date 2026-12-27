package com.nuvio.app.features.rclone.sim

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.nuvio.app.features.rclone.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

/**
 * The Android side of the quiet index (SIM, Robolectric): the system's notification manager is the fake notifier. A real
 * index run through the worker's own chunk function posts nothing, an old indexing notification is removed, and the
 * queue work is plain (not foreground, not expedited) with battery-not-low and storage-not-low constraints.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RcloneIndexQuietNotifySimTest {
    private lateinit var context: Context
    private lateinit var manager: NotificationManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        RcloneFiles.initialize(context)
    }

    private fun postLegacyNotification() {
        manager.createNotificationChannel(NotificationChannel("rclone_index", "Cloud indexing", NotificationManager.IMPORTANCE_LOW))
        val legacy = Notification.Builder(context, "rclone_index").setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Indexing cloud files").build()
        manager.notify(4611, legacy)
    }

    @Test
    fun n1_aRealIndexRunInChunksPostsNoNotification() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
        RcloneIndexBackground.initialize(context)
        QuietSim.withRig { store, _, _ ->
            val seen = mutableListOf<Int>()
            val results = mutableListOf<androidx.work.ListenableWorker.Result>()
            val outcomes = QuietSim.chunks {
                val result = runIndexChunk(listOf(QuietSim.REMOTE), QuietSim.CHUNK_BUDGET_MS)
                results += result
                seen += shadowOf(manager).size()
                // The worker's answer for "more to do" is success plus a queued next chunk; "done" is success.
                if (store.status(QuietSim.REMOTE).state == IndexRunState.Idle) ChunkOutcome.Done else ChunkOutcome.More
            }
            assertEquals(ChunkOutcome.Done, outcomes.last())
            assertTrue(outcomes.size >= 3, "several chunks: ${outcomes.size}")
            assertTrue(results.all { it == androidx.work.ListenableWorker.Result.success() }, "worker results $results")
            assertTrue(seen.all { it == 0 }, "notifications after each chunk: $seen")
            assertEquals(0, shadowOf(manager).size(), "notifications at the end")
            assertEquals(oracleVideos(), store.status(QuietSim.REMOTE).files)
            val queued = WorkManager.getInstance(context).getWorkInfosForUniqueWork(RcloneIndexBackground.QUEUE_WORK).get()
            assertTrue(queued.isNotEmpty() && queued.all { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }, "next chunks wait in WorkManager: ${queued.map { it.state }}")
            println("QUIET n1: ${outcomes.size} chunks, notifications posted: 0, next chunks queued: ${queued.size}")
        }
    }

    @Test
    fun n9_theFirstStartOfTheNewVersionCancelsTheOld420QueueOnceAndOnlyFromTheApp() {
        context.getSharedPreferences(RcloneIndexBackground.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val work = WorkManager.getInstance(context)
        val old = androidx.work.OneTimeWorkRequestBuilder<RcloneIndexQueueWorker>().setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build()
        work.enqueueUniqueWork(RcloneIndexBackground.QUEUE_WORK, androidx.work.ExistingWorkPolicy.KEEP, old).result.get()
        // A worker's own initialize never cancels the chunk that is calling it.
        RcloneIndexBackground.initialize(context)
        assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfoById(old.id).get()?.state)
        RcloneIndexBackground.initialize(context, fromApp = true)
        assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfoById(old.id).get()?.state)
        // Done once: work queued after that stays.
        val fresh = androidx.work.OneTimeWorkRequestBuilder<RcloneIndexQueueWorker>().setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build()
        work.enqueueUniqueWork(RcloneIndexBackground.QUEUE_WORK, androidx.work.ExistingWorkPolicy.KEEP, fresh).result.get()
        RcloneIndexBackground.initialize(context, fromApp = true)
        assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfoById(fresh.id).get()?.state)
    }

    private fun oracleVideos(): Long = SimFixtures.named("plain").videos.size.toLong()

    @Test
    fun n2_anIndexingNotificationFromAnOlderVersionIsRemovedAtStart() {
        postLegacyNotification()
        assertEquals(1, shadowOf(manager).size())
        RcloneIndexBackground.initialize(context)
        assertEquals(0, shadowOf(manager).size(), "the old notification is gone")
        assertNull(manager.getNotificationChannel("rclone_index"), "and its channel")
    }

    @Test
    fun n3_theQueueWorkIsPlainWithBatteryAndStorageConstraints() {
        RcloneIndexBackground.initialize(context)
        RcloneIndexBackground.ensureRunning()
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(RcloneIndexBackground.QUEUE_WORK).get()
        assertEquals(1, infos.size)
        val expected = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        assertEquals(expected, infos.single().constraints, "network, battery not low and storage not low; no charging, no idle")
        assertEquals(0, shadowOf(manager).size(), "scheduling posts nothing")
        // A worker that never supplies foreground info cannot be promoted to a foreground notification.
        val worker = TestListenableWorkerBuilder<RcloneIndexQueueWorker>(context).build()
        assertFailsWith<IllegalStateException> { runBlocking { worker.getForegroundInfo() } }
    }
}

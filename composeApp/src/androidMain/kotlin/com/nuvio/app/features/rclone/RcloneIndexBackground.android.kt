package com.nuvio.app.features.rclone

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import com.nuvio.app.features.livetv.LiveTvStorage
import java.util.concurrent.TimeUnit

internal actual object RcloneIndexBackground {
    internal const val KEY_REMOTE = "remote"
    private const val TAG = "rclone-index"

    @Volatile
    private var context: Context? = null

    internal fun contextOrNull(): Context? = context

    /**
     * [fromApp] is true only for the app's own start (MainActivity), never for a worker: the one-time cancel below
     * must not hit the chunk that is calling it.
     */
    fun initialize(appContext: Context, fromApp: Boolean = false) {
        val app = appContext.applicationContext
        val changed = context !== app
        context = app
        if (changed) removeLegacyNotification(app)
        if (fromApp) cancelLegacyQueueOnce(app)
    }

    /**
     * 4.2.0 queued its index work as expedited work under the same unique name. A request still pending after the
     * update would run as the new worker, which has no foreground info, and an expedited run needs one on API below
     * 31. The first start of the new version cancels it before anything is queued; the queue is re-booked after that.
     */
    internal fun cancelLegacyQueueOnce(appContext: Context) {
        val preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (preferences.getBoolean(LEGACY_QUEUE_CANCELLED, false)) return
        runCatching { WorkManager.getInstance(appContext).cancelUniqueWork(QUEUE_WORK) }
        preferences.edit().putBoolean(LEGACY_QUEUE_CANCELLED, true).apply()
    }

    /** Older versions showed a foreground notification while indexing; its channel is removed so none is left behind. */
    private fun removeLegacyNotification(appContext: Context) {
        runCatching {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(LEGACY_NOTIFICATION_ID)
            if (Build.VERSION.SDK_INT >= 26) manager.deleteNotificationChannel(LEGACY_CHANNEL)
        }
    }

    private fun constraints(): Constraints {
        val settings = RcloneIndexSettingsStore.current()
        return Constraints.Builder()
            // Any connection by default; UNMETERED is Wi-Fi (and other flat-rate links) only.
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(settings.onlyWhileCharging)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
    }

    actual fun schedule(remote: String) {
        val appContext = context ?: return
        // The first background check is a day away: the index was just built or rechecked. UPDATE keeps a job that
        // already exists on its timing and only swaps its constraints, so the 24-hour rhythm is not pushed back every
        // time a run finishes, and a changed setting applies to the jobs already booked. The job only wakes the
        // chunked queue (RcloneIndexQueueWorker), which decides what is due.
        val request = PeriodicWorkRequestBuilder<RcloneIndexWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(24, TimeUnit.HOURS)
            .setConstraints(constraints())
            .setInputData(workDataOf(KEY_REMOTE to remote))
            .addTag(TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork("$TAG:$remote", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    actual fun cancelAll() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext).cancelAllWorkByTag(TAG)
    }

    private fun chunkRequest(delayMs: Long): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<RcloneIndexQueueWorker>()
            .setConstraints(constraints())
            // Not expedited and not foreground: no notification, and the system picks the time.
            .setBackoffCriteria(BackoffPolicy.LINEAR, RCLONE_INDEX_RETRY_MS, TimeUnit.MILLISECONDS)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .build()

    actual fun ensureRunning() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext).enqueueUniqueWork(QUEUE_WORK, ExistingWorkPolicy.KEEP, chunkRequest(0))
    }

    /** Called by a chunk that has more to do: the next one starts after [RCLONE_INDEX_NEXT_CHUNK_MS], appended to the running one. */
    internal fun nextChunk() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(QUEUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, chunkRequest(RCLONE_INDEX_NEXT_CHUNK_MS))
    }

    actual fun stopRunning() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext).cancelUniqueWork(QUEUE_WORK)
    }

    internal const val QUEUE_WORK = "$TAG:queue"
    internal const val PREFS = "rclone_index_background"
    internal const val LEGACY_QUEUE_CANCELLED = "legacy_queue_cancelled_420"
    private const val LEGACY_CHANNEL = "rclone_index"
    private const val LEGACY_NOTIFICATION_ID = 4611
}

/**
 * One chunk of the index, as unique WorkManager work with no notification. It may start in a fresh process, so it
 * prepares the storage the Cloud tab uses and waits for rclone to come up. At most [RCLONE_INDEX_CHUNK_MS] of work,
 * ending at a checkpoint; the next chunk resumes from it. A device that is warm, in battery saver or playing a video
 * holds the chunk (retry with a backoff).
 */
class RcloneIndexQueueWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        RcloneIndexBackground.initialize(applicationContext)
        RcloneFiles.initialize(applicationContext)
        AppFileCache.initialize(applicationContext)
        LiveTvStorage.initialize(applicationContext)
        DownloadNetworkGuard.initialize(applicationContext)
        RcloneLibrary.ensureLoaded()
        // Empty when rclone cannot start unattended (an encrypted config whose password was not remembered).
        val remotes = RcloneLibrary.selectedRemotesForIndex()
        if (remotes.isEmpty()) return Result.success()
        return runIndexChunk(remotes)
    }
}

/** One chunk and what it asks of WorkManager: nothing, the next chunk, or a retry with a backoff. No notification in any case. */
internal suspend fun runIndexChunk(remotes: List<String>, budgetMs: Long = RCLONE_INDEX_CHUNK_MS): ListenableWorker.Result =
    when (RcloneIndexing.runChunk(remotes, budgetMs)) {
        ChunkOutcome.Done -> ListenableWorker.Result.success()
        ChunkOutcome.More -> {
            RcloneIndexBackground.nextChunk()
            ListenableWorker.Result.success()
        }
        ChunkOutcome.Paused, ChunkOutcome.Failed -> ListenableWorker.Result.retry()
    }

/** The 24-hour wake-up of one remote: starts the chunked queue, which lists only what is due. */
class RcloneIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (inputData.getString(RcloneIndexBackground.KEY_REMOTE) == null) return Result.success()
        RcloneIndexBackground.initialize(applicationContext)
        RcloneFiles.initialize(applicationContext)
        RcloneIndexBackground.ensureRunning()
        return Result.success()
    }
}

/** The device half of the index gate: thermal status (API 29+), battery saver, battery level and free storage. */
internal actual object RcloneIndexEnvironment {
    actual fun read(): IndexConditions {
        val context = RcloneIndexBackground.contextOrNull() ?: return IndexConditions()
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val stats = runCatching { StatFs(context.filesDir.path) }.getOrNull()
        return IndexConditions(
            thermalHot = IndexGateLogic.androidThermalHot(thermal),
            batterySaver = power?.isPowerSaveMode == true,
            batteryLow = IndexGateLogic.batteryLow(percent, charging),
            storageLow = stats?.let { IndexGateLogic.storageLow(it.availableBytes, it.totalBytes) } == true,
        )
    }
}

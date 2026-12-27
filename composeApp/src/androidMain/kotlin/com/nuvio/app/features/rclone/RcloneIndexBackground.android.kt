package com.nuvio.app.features.rclone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_index_channel
import nuvio.composeapp.generated.resources.rclone_index_notification_title
import nuvio.composeapp.generated.resources.rclone_index_notification_waiting
import nuvio.composeapp.generated.resources.rclone_index_running
import nuvio.composeapp.generated.resources.rclone_index_stop
import nuvio.composeapp.generated.resources.rclone_index_wifi_wait
import org.jetbrains.compose.resources.getString

internal actual object RcloneIndexBackground {
    internal const val KEY_REMOTE = "remote"
    private const val TAG = "rclone-index"

    @Volatile
    private var context: Context? = null

    fun initialize(appContext: Context) {
        context = appContext.applicationContext
    }

    actual fun schedule(remote: String) {
        val appContext = context ?: return
        val settings = RcloneIndexSettingsStore.current()
        // The first background run is a day away: the index was just built or rechecked. UPDATE keeps a job that
        // already exists on its timing and only swaps its constraints, so the 24-hour rhythm is not pushed back every
        // time a run finishes, and a changed setting applies to the jobs already booked.
        val request = PeriodicWorkRequestBuilder<RcloneIndexWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(24, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    // Any connection by default; UNMETERED is Wi-Fi (and other flat-rate links) only.
                    .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresCharging(settings.onlyWhileCharging)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .setInputData(workDataOf(KEY_REMOTE to remote))
            .addTag(TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork("$TAG:$remote", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    actual fun cancelAll() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext).cancelAllWorkByTag(TAG)
    }

    actual fun ensureRunning() {
        val appContext = context ?: return
        // Not tied to "only while charging": this is the work the user asked for. Wi-Fi only still applies.
        val request = OneTimeWorkRequestBuilder<RcloneIndexQueueWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (RcloneIndexSettingsStore.current().wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(QUEUE_WORK, ExistingWorkPolicy.KEEP, request)
    }

    actual fun stopRunning() {
        val appContext = context ?: return
        WorkManager.getInstance(appContext).cancelUniqueWork(QUEUE_WORK)
    }

    internal const val QUEUE_WORK = "$TAG:queue"
}

/**
 * Runs while the index queue has work, so Android keeps the process alive with a notification ("Indexing <remote> ·
 * N files", with Stop). The queue itself is [RcloneIndexing]'s; this worker starts it in a fresh process (the
 * remotes that have no index or are due), mirrors its state in the notification and ends when it is empty.
 */
class RcloneIndexQueueWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun getForegroundInfo(): ForegroundInfo = RcloneIndexNotification.info(applicationContext, RcloneIndexing.state.value)

    override suspend fun doWork(): Result {
        RcloneIndexBackground.initialize(applicationContext)
        RcloneFiles.initialize(applicationContext)
        AppFileCache.initialize(applicationContext)
        LiveTvStorage.initialize(applicationContext)
        DownloadNetworkGuard.initialize(applicationContext)
        runCatching { setForeground(getForegroundInfo()) }
        RcloneLibrary.ensureLoaded()
        // Empty when rclone cannot start unattended (an encrypted config whose password was not remembered).
        val remotes = RcloneLibrary.selectedRemotesForIndex()
        return coroutineScope {
            val mirror = launch {
                RcloneIndexing.state.collect { state ->
                    runCatching { setForeground(RcloneIndexNotification.info(applicationContext, state)) }
                    // Progress ticks per folder: one notification update every 1.5 s is plenty.
                    delay(1500)
                }
            }
            try {
                val finished = withTimeoutOrNull(RCLONE_INDEX_QUEUE_BUDGET_MS) {
                    if (remotes.isNotEmpty()) RcloneIndexing.recheckDue(remotes)
                    // Remotes the user queued by hand are waited for too.
                    RcloneIndexing.state.first { !it.busy }
                    true
                }
                if (finished == true) Result.success() else Result.retry()
            } finally {
                mirror.cancel()
            }
        }
    }
}

/** A foreground worker may run for hours; WorkManager ends it at its own limit, and this asks to be continued. */
private const val RCLONE_INDEX_QUEUE_BUDGET_MS = 6 * 60 * 60 * 1000L

/** The notification of [RcloneIndexQueueWorker]. */
internal object RcloneIndexNotification {
    private const val CHANNEL = "rclone_index"
    private const val ID = 4611

    fun info(context: Context, state: RcloneIndexState): ForegroundInfo {
        ensureChannel(context)
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        return ForegroundInfo(ID, build(context, state), type)
    }

    private fun build(context: Context, state: RcloneIndexState): Notification {
        val remote = state.running
        val title = runBlocking { getString(Res.string.rclone_index_notification_title) }
        val text = when {
            remote != null -> runBlocking { getString(Res.string.rclone_index_running, remote, formatCount(state.runningFiles)) }
            state.waitingForWifi -> runBlocking { getString(Res.string.rclone_index_wifi_wait) }
            else -> runBlocking { getString(Res.string.rclone_index_notification_waiting, state.queued.size) }
        }
        val stop = PendingIntent.getBroadcast(
            context,
            ID,
            Intent(context, RcloneIndexStopReceiver::class.java).setAction(RcloneIndexStopReceiver.ACTION_STOP).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, ID, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(0, runBlocking { getString(Res.string.rclone_index_stop) }, stop)
            .build()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, runBlocking { getString(Res.string.rclone_index_channel) }, NotificationManager.IMPORTANCE_LOW),
        )
    }
}

/** The Stop button of the notification: cancels the run (checkpoint kept) and clears the queue. */
class RcloneIndexStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_STOP) return
        RcloneIndexBackground.initialize(context.applicationContext)
        RcloneIndexing.stopAll()
    }

    companion object {
        const val ACTION_STOP = "com.nuvio.app.rclone.action.STOP_INDEX"
    }
}

/**
 * Rechecks one remote's index. It may start in a fresh process, so it prepares the storage the Cloud tab uses,
 * waits for rclone to come up, and resumes an unfinished run from its checkpoint. A run that does not finish in
 * the time budget asks WorkManager to try again; the work already done stays in the database.
 */
class RcloneIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val remote = inputData.getString(RcloneIndexBackground.KEY_REMOTE) ?: return Result.success()
        RcloneIndexBackground.initialize(applicationContext)
        RcloneFiles.initialize(applicationContext)
        AppFileCache.initialize(applicationContext)
        LiveTvStorage.initialize(applicationContext)
        // Empty when rclone cannot start unattended (an encrypted config whose password was not remembered).
        if (remote !in RcloneLibrary.selectedRemotesForIndex()) return Result.success()
        val finished = withTimeoutOrNull(RCLONE_INDEX_BACKGROUND_BUDGET_MS) { RcloneIndexing.recheckDue(listOf(remote)) }
        return if (finished == true) Result.success() else Result.retry()
    }
}

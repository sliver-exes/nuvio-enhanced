package com.nuvio.app.features.archive

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nuvio.app.features.downloads.DownloadsLiveStatusPlatform
import com.nuvio.app.features.downloads.DownloadsNotificationActionReceiver
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_extract_cancel
import nuvio.composeapp.generated.resources.archive_extract_notification_title
import org.jetbrains.compose.resources.getString

internal actual object ArchiveBackground {
    private const val WORK = "archive-extract"

    /** Keeps the process alive while an extraction runs: a foreground worker with a progress notification. */
    actual fun schedule() {
        val context = DownloadsPlatformDownloader.applicationContext() ?: return
        val request = OneTimeWorkRequestBuilder<ArchiveExtractWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(WORK)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }
}

/**
 * Runs while archive extractions run, so Android does not end the process when the app is left. In a fresh
 * process it reloads the downloads, which restarts the stored extractions ([ArchiveJobs.resumePending]); it
 * mirrors nothing itself: the job notification (same id) is the foreground notification and carries Cancel.
 * When WorkManager stops it, the jobs are suspended (stored, partial video kept) and the work is retried.
 */
class ArchiveExtractWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    override suspend fun doWork(): Result {
        // A worker can start the process without the activity: set up what the downloads need.
        DownloadsPlatformDownloader.scheduler(applicationContext)
        DownloadsLiveStatusPlatform.initialize(applicationContext)
        DownloadsRepository.ensureLoaded()
        ArchiveJobs.resumePending()
        if (ArchiveJobs.primary() == null) return Result.success()
        runCatching { setForeground(foregroundInfo(applicationContext)) }
        return try {
            // Give resumed jobs a moment to register before looking at the count.
            delay(1_000L)
            while (ArchiveJobs.runningCount() > 0) delay(1_000L)
            Result.success()
        } catch (cancelled: CancellationException) {
            ArchiveJobs.suspendAll()
            throw cancelled
        }
    }

    private fun foregroundInfo(context: Context): ForegroundInfo {
        val (id, title) = ArchiveJobs.primary() ?: ("archive" to "")
        val notificationId = DownloadsLiveStatusPlatform.notificationId("extract:$id")
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        return ForegroundInfo(notificationId, notification(context, id, title, notificationId), type)
    }

    private fun notification(context: Context, downloadId: String, title: String, notificationId: Int): Notification {
        val item = DownloadsRepository.downloadById(downloadId)
        if (item != null) {
            val job = ArchiveJobs.states.value[downloadId]
            return DownloadsLiveStatusPlatform.buildExtractNotification(
                context, item, job?.bytesDone ?: 0L, job?.bytesTotal ?: 0L,
            )
        }
        return fallbackNotification(context, downloadId, title, notificationId)
    }

    private fun fallbackNotification(context: Context, downloadId: String, title: String, notificationId: Int): Notification =
        NotificationCompat.Builder(context, DownloadsLiveStatusPlatform.channelId)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(runBlocking { getString(Res.string.archive_extract_notification_title, title) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, 0, true)
            .addAction(
                0,
                runBlocking { getString(Res.string.archive_extract_cancel) },
                PendingIntent.getBroadcast(
                    context,
                    notificationId,
                    Intent(context, DownloadsNotificationActionReceiver::class.java).apply {
                        action = DownloadsNotificationActionReceiver.actionCancelExtract
                        putExtra(DownloadsNotificationActionReceiver.extraDownloadId, downloadId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
}

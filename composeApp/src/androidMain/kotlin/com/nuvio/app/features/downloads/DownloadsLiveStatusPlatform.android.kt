package com.nuvio.app.features.downloads

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nuvio.app.core.deeplink.buildDownloadsDeepLinkUrl
import com.nuvio.app.features.settings.AppIconPlatform
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import java.util.concurrent.ConcurrentHashMap

internal actual object DownloadsLiveStatusPlatform {
    internal const val channelId = "downloads_live_status"
    private const val notificationsPrefName = "nuvio_download_live_notifications"
    private const val trackedDownloadIdsKey = "tracked_download_ids"
    private const val permissionRequestCode = 4608
    private const val groupKey = "nuvio_downloads_group"
    private const val finishedGroupKey = "nuvio_downloads_finished_group"
    private const val summaryNotificationId = 4609

    private var appContext: Context? = null
    private val lastRenderStateById = mutableMapOf<String, RenderState>()
    private val startedAtById = ConcurrentHashMap<String, Long>()
    private val lastPostById = ConcurrentHashMap<String, Pair<DownloadStatus, Long>>()
    private val iconById = ConcurrentHashMap<String, Bitmap>()
    private var lastSummaryCount = 0
    private var lastFinishedLabel: String? = null
    private var lastShownFinished: String? = null
    private var currentActivity: ComponentActivity? = null
    private var permissionRequested = false

    fun initialize(context: Context) {
        appContext = context.applicationContext
        ensureNotificationChannel()
    }

    fun bindActivity(activity: ComponentActivity) {
        currentActivity = activity
    }

    fun unbindActivity(activity: ComponentActivity) {
        if (currentActivity === activity) currentActivity = null
    }

    fun handlePermissionRequestResult(requestCode: Int): Boolean {
        if (requestCode != permissionRequestCode) return false
        ensureNotificationChannel()
        return true
    }

    actual fun onItemsChanged(items: List<DownloadItem>) {
        // An unpack shown as a download has its own notification (see buildExtractNotification).
        syncNotifications(items.filterNot { it.extracting })
    }

    private fun syncNotifications(items: List<DownloadItem>) {
        val context = appContext ?: return
        if (items.any { it.status == DownloadStatus.Downloading }) requestNotificationPermission(context)
        if (!canPostNotifications(context)) return

        val manager = NotificationManagerCompat.from(context)
        val trackedBefore = preferences(context)
            .getStringSet(trackedDownloadIdsKey, emptySet())
            .orEmpty()
            .toMutableSet()

        val activeItems = items.filter { item ->
            item.status == DownloadStatus.Downloading ||
                item.status == DownloadStatus.Paused ||
                item.status == DownloadStatus.Failed
        }
        val managedIds = DownloadsPlatformDownloader.managedTransfers().map { it.item.id }.toSet()

        val trackedNow = managedIds.toMutableSet()
        activeItems.filterNot { it.id in managedIds }.forEach { item ->
            val renderState = RenderState(
                status = item.status,
                progressPercent = progressPercent(item),
                downloadedBucket = item.downloadedBytes / (512L * 1024L),
                totalBytes = item.totalBytes,
                errorMessage = item.errorMessage,
            )

            val existingState = lastRenderStateById[item.id]
            if (existingState == renderState) {
                trackedNow += item.id
                return@forEach
            }

            manager.notify(notificationId(item.id), buildNotification(context, item))
            lastRenderStateById[item.id] = renderState
            trackedNow += item.id
        }

        val staleIds = trackedBefore - trackedNow
        staleIds.forEach { downloadId ->
            manager.cancel(notificationId(downloadId))
            lastRenderStateById.remove(downloadId)
        }

        preferences(context)
            .edit()
            .putStringSet(trackedDownloadIdsKey, trackedNow)
            .apply()
    }

    internal fun notifyTransfer(item: DownloadItem) {
        val context = appContext ?: return
        if (!canPostNotifications(context)) return
        val manager = NotificationManagerCompat.from(context)
        val now = System.currentTimeMillis()
        val last = lastPostById[item.id]
        if (item.status == DownloadStatus.Downloading && last != null && last.first == item.status && now - last.second < 1_000L) return
        lastPostById[item.id] = item.status to now
        if (item.status == DownloadStatus.Completed) {
            // build first: removeNotification drops the cached icon this notification reuses
            val done = buildNotification(context, item)
            lastFinishedLabel = item.notificationTitle()
            removeNotification(item.id)
            manager.notify(notificationId("done:${item.id}"), done)
        } else {
            val active = item.status == DownloadStatus.Downloading
            manager.cancel(notificationId(if (active) "inactive:${item.id}" else item.id))
            manager.notify(notificationId(if (active) item.id else "inactive:${item.id}"), buildNotification(context, item))
        }
        updateGroupSummary(context, manager)
    }

    private fun updateGroupSummary(context: Context, manager: NotificationManagerCompat) {
        val count = DownloadsPlatformDownloader.managedTransfers().count { it.item.status == DownloadStatus.Downloading }
        val finished = lastFinishedLabel
        if (count == lastSummaryCount && finished == lastShownFinished) return
        lastSummaryCount = count
        lastShownFinished = finished
        // keep the summary while any download is active so children are never ungrouped mid-run
        if (count < 1) {
            manager.cancel(summaryNotificationId)
            return
        }
        val summary = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(runBlocking { getString(Res.string.downloads_live_group_summary, count) })
            .setContentText(finished?.let { runBlocking { getString(Res.string.downloads_live_finished, it) } })
            .setGroup(groupKey)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        manager.notify(summaryNotificationId, summary)
    }

    internal fun removeNotification(downloadId: String) {
        startedAtById.remove(downloadId)
        lastPostById.remove(downloadId)
        iconById.remove(downloadId)
        val context = appContext ?: return
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(notificationId(downloadId))
        manager.cancel(notificationId("inactive:$downloadId"))
        manager.cancel(notificationId("done:$downloadId"))
        // The last active download may be the one just removed: drop the summary with it.
        updateGroupSummary(context, manager)
    }

    /**
     * The notification of an archive extraction: the download notification of [item] (title, artwork, percent bar,
     * size, speed and time left) in its Extracting form, with Cancel as the only action. Speed comes from the
     * tracker, where the extraction records it under the download's id.
     */
    internal fun buildExtractNotification(
        context: Context,
        item: DownloadItem,
        bytesDone: Long,
        bytesTotal: Long,
    ): android.app.Notification = buildNotification(
        context,
        item.copy(
            status = DownloadStatus.Downloading,
            downloadedBytes = bytesDone.coerceAtLeast(0L),
            totalBytes = bytesTotal.takeIf { it > 0L },
            extracting = true,
        ),
    )

    internal fun buildNotification(context: Context, item: DownloadItem): android.app.Notification {
        val subtitle = buildSubtitle(item)
        val launchIntent = Intent().apply {
            component = AppIconPlatform.currentLauncherComponent(context)
            action = Intent.ACTION_VIEW
            data = android.net.Uri.parse(buildDownloadsDeepLinkUrl())
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val launchPendingIntent = PendingIntent.getActivity(
            context,
            notificationId(item.id),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notificationBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(item.notificationTitle())
            .setContentText(subtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setOnlyAlertOnce(true)
            .setContentIntent(launchPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        DownloadNotificationArtwork.bitmap(item)?.let { iconById[item.id] = it }
        iconById[item.id]?.let(notificationBuilder::setLargeIcon)

        when (item.status) {
            DownloadStatus.Downloading -> {
                // fixed when/sort key keep the row's position in the group stable across updates
                val startedAt = startedAtById.getOrPut(item.id) { System.currentTimeMillis() }
                notificationBuilder
                    .setGroup(groupKey)
                    .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                    .setWhen(startedAt)
                    .setShowWhen(false)
                    .setSortKey(startedAt.toString().padStart(16, '0'))
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                if (item.extracting) {
                    notificationBuilder.addAction(
                        0,
                        runBlocking { getString(Res.string.action_cancel) },
                        buildActionPendingIntent(
                            context = context,
                            action = DownloadsNotificationActionReceiver.actionCancelExtract,
                            downloadId = item.id,
                            fileName = item.fileName,
                        ),
                    )
                } else {
                    notificationBuilder
                        .addAction(
                            0,
                            runBlocking { getString(Res.string.compose_action_pause) },
                            buildActionPendingIntent(
                                context = context,
                                action = DownloadsNotificationActionReceiver.actionPause,
                                downloadId = item.id,
                                fileName = item.fileName,
                            ),
                        )
                        .addAction(cancelAction(context, item))
                }

                val progress = progressPercent(item)
                if (progress >= 0) {
                    notificationBuilder.setProgress(100, progress, false)
                } else {
                    notificationBuilder.setProgress(100, 0, true)
                }
            }

            DownloadStatus.Completed -> {
                notificationBuilder
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    // own group so the system doesn't fold it into the active group's aggregate
                    .setGroup(finishedGroupKey)
                    .setProgress(0, 0, false)
            }

            DownloadStatus.Paused,
            DownloadStatus.Failed,
            DownloadStatus.Queued,
            -> {
                notificationBuilder
                    .setOngoing(false)
                    .setAutoCancel(false)
                    .setPriority(
                        if (item.status == DownloadStatus.Failed) {
                            NotificationCompat.PRIORITY_DEFAULT
                        } else {
                            NotificationCompat.PRIORITY_LOW
                        },
                    )
                    .setProgress(0, 0, false)
                    .addAction(
                        0,
                        runBlocking {
                            getString(if (item.status == DownloadStatus.Failed) Res.string.action_retry else Res.string.action_resume)
                        },
                        buildActionPendingIntent(
                            context = context,
                            action = DownloadsNotificationActionReceiver.actionResume,
                            downloadId = item.id,
                            fileName = item.fileName,
                        ),
                    )
                    .addAction(cancelAction(context, item))
            }
        }

        return notificationBuilder.build()
    }

    private fun cancelAction(context: Context, item: DownloadItem) = NotificationCompat.Action(
        0,
        runBlocking { getString(Res.string.action_cancel) },
        buildActionPendingIntent(
            context = context,
            action = DownloadsNotificationActionReceiver.actionCancel,
            downloadId = item.id,
            fileName = item.fileName,
        ),
    )

    private fun buildSubtitle(item: DownloadItem): String {
        val detail = item.episodeCode() ?: item.displaySubtitle
        return when (item.status) {
            DownloadStatus.Downloading -> if (item.extracting) {
                val done = formatBytes(item.downloadedBytes)
                val total = item.totalBytes?.let(::formatBytes)
                val progress = if (total != null) {
                    runBlocking { getString(Res.string.downloads_live_extracting_with_total, detail, done, total) }
                } else {
                    runBlocking { getString(Res.string.downloads_live_extracting, detail, done) }
                }
                (listOf(progress) + speedAndTimeLeft(item)).joinToString(DownloadTextSeparator)
            } else if (item.torrent != null && item.downloadedBytes <= 0L) {
                runBlocking { getString(Res.string.downloads_live_torrent_waiting) }
            } else {
                val downloaded = formatBytes(item.downloadedBytes)
                val total = item.totalBytes?.let(::formatBytes)
                val progress = if (total != null) {
                    runBlocking { getString(Res.string.downloads_live_downloading_with_total, detail, downloaded, total) }
                } else {
                    runBlocking { getString(Res.string.downloads_live_downloading, detail, downloaded) }
                }
                (listOf(progress) + speedAndTimeLeft(item)).joinToString(DownloadTextSeparator)
            }

            DownloadStatus.Paused -> runBlocking { getString(Res.string.downloads_live_paused, detail) }
            DownloadStatus.Failed -> item.errorMessage?.takeIf { it.isNotBlank() } ?: runBlocking { getString(Res.string.downloads_live_failed) }
            DownloadStatus.Completed -> item.episodeCode()?.let {
                runBlocking { getString(Res.string.downloads_live_completed_episode, item.seasonNumber ?: 0, item.episodeNumber ?: 0) }
            } ?: runBlocking { getString(Res.string.downloads_live_completed) }
            DownloadStatus.Queued -> runBlocking { getString(Res.string.downloads_status_queued) }
        }
    }

    private fun speedAndTimeLeft(item: DownloadItem): List<String> {
        val speed = DownloadSpeedStore.tracker.speeds[item.id]?.takeIf { it > 0L }
            ?: return emptyList()
        val speedText = runBlocking { formatDownloadSpeed(speed, getString(Res.string.downloads_speed)) }
        val total = item.totalBytes?.takeIf { it > 0L } ?: return listOf(speedText)
        val remainingMs = (total - item.downloadedBytes).coerceAtLeast(0L) * 1_000L / speed
        val totalMinutes = (remainingMs / 60_000L).coerceAtLeast(1L)
        val timeLeft = runBlocking {
            if (totalMinutes >= 60L) {
                getString(Res.string.home_continue_watching_hours_minutes_left, totalMinutes / 60L, totalMinutes % 60L)
            } else {
                getString(Res.string.home_continue_watching_minutes_left, totalMinutes)
            }
        }
        return listOf(speedText, timeLeft)
    }

    private fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L).toDouble()
        val units = runBlocking {
            arrayOf(
                getString(Res.string.unit_bytes_b),
                getString(Res.string.unit_bytes_kb),
                getString(Res.string.unit_bytes_mb),
                getString(Res.string.unit_bytes_gb),
                getString(Res.string.unit_bytes_tb),
            )
        }
        var value = safe
        var unitIndex = 0
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex += 1
        }
        return if (unitIndex == 0) {
            "${value.toLong()} ${units[unitIndex]}"
        } else {
            "${"%.1f".format(value)} ${units[unitIndex]}"
        }
    }

    private fun progressPercent(item: DownloadItem): Int {
        val total = item.totalBytes?.takeIf { it > 0L } ?: return -1
        return ((item.downloadedBytes.toDouble() / total.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 100)
    }

    private fun buildActionPendingIntent(
        context: Context,
        action: String,
        downloadId: String,
        fileName: String,
    ): PendingIntent {
        val intent = Intent(context, DownloadsNotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(DownloadsNotificationActionReceiver.extraDownloadId, downloadId)
            putExtra(AndroidDownloadScheduler.FILE_NAME, fileName)
        }
        return PendingIntent.getBroadcast(
            context,
            notificationId("$action:$downloadId"),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureNotificationChannel() {
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (manager.getNotificationChannel(channelId) != null) return

        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                runBlocking { getString(Res.string.downloads_channel_name) },
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = runBlocking { getString(Res.string.downloads_channel_description) }
            },
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionState = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            if (permissionState != PackageManager.PERMISSION_GRANTED) {
                return false
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun requestNotificationPermission(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || permissionRequested) return
        val activity = currentActivity ?: return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        permissionRequested = true
        activity.runOnUiThread {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                permissionRequestCode,
            )
        }
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(notificationsPrefName, Context.MODE_PRIVATE)

    internal fun notificationId(downloadId: String): Int = (downloadId.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

    private data class RenderState(
        val status: DownloadStatus,
        val progressPercent: Int,
        val downloadedBucket: Long,
        val totalBytes: Long?,
        val errorMessage: String?,
    )
}

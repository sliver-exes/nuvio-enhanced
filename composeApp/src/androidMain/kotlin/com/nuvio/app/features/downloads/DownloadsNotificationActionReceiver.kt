package com.nuvio.app.features.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileStorage

class DownloadsNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val downloadId = intent.getStringExtra(extraDownloadId)?.trim().orEmpty()
        if (downloadId.isBlank()) return
        if (action == actionCancelExtract) {
            com.nuvio.app.features.archive.ArchiveJobs.cancel(downloadId)
            return
        }

        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        DownloadsLiveStatusPlatform.initialize(context.applicationContext)
        val fileName = intent.getStringExtra(AndroidDownloadScheduler.FILE_NAME)
        val transfer = fileName?.let(scheduler.store::get)?.takeIf { it.item.id == downloadId }
        if (transfer != null && action != actionCancel) {
            when (action) {
                actionPause -> scheduler.pause(transfer.item.fileName)
                actionResume -> if (transfer.item.status == DownloadStatus.Paused || transfer.item.status == DownloadStatus.Failed) {
                    scheduler.enqueue(transfer.item)
                    DownloadsRepository.reattachBackgroundDownload(downloadId)
                }
            }
            return
        }

        // The download list is stored per profile; a cold process would read profile 1's.
        ProfileStorage.initialize(context.applicationContext)
        ProfileRepository.restoreActiveProfileFromCache()
        DownloadsStorage.initialize(context.applicationContext)
        DownloadsPlatformDownloader.initialize(context.applicationContext)
        DownloadsLiveStatusPlatform.initialize(context.applicationContext)
        DownloadsRepository.ensureLoaded()

        when (action) {
            actionPause -> DownloadsRepository.pauseDownload(downloadId)
            actionResume -> DownloadsRepository.resumeDownload(downloadId)
            actionCancel -> DownloadsRepository.cancelDownload(downloadId)
        }
    }

    companion object {
        const val actionPause = "com.nuvio.app.downloads.action.PAUSE"
        const val actionResume = "com.nuvio.app.downloads.action.RESUME"
        const val actionCancel = "com.nuvio.app.downloads.action.CANCEL"
        const val actionCancelExtract = "com.nuvio.app.downloads.action.CANCEL_EXTRACT"
        const val extraDownloadId = "download_id"
    }
}

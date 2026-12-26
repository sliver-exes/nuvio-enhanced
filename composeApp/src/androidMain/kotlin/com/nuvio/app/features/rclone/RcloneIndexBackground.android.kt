package com.nuvio.app.features.rclone

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.livetv.LiveTvStorage
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withTimeoutOrNull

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

package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.BackgroundTasks.BGProcessingTask
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

private const val RCLONE_INDEX_TASK_ID = "com.nuvio.app.rclone-index"
private const val RECHECK_DELAY_SECONDS = 24.0 * 60 * 60
private const val NETWORK_PROBE_MS = 1500L

/** Called once from the app delegate before launch finishes: iOS only accepts a task handler registered then. */
fun registerRcloneIndexTask() = RcloneIndexBackground.register()

@OptIn(ExperimentalForeignApi::class)
internal actual object RcloneIndexBackground {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var registered = false

    fun register() {
        if (registered) return
        registered = true
        BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(RCLONE_INDEX_TASK_ID, null) { task ->
            val processing = task as? BGProcessingTask
            if (processing == null) {
                task?.setTaskCompletedWithSuccess(false)
            } else {
                runCheck(processing)
            }
        }
    }

    // iOS keeps one pending request per identifier, so this replaces the earlier one. It is the same for every remote.
    actual fun schedule(remote: String) {
        val request = BGProcessingTaskRequest(identifier = RCLONE_INDEX_TASK_ID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = RcloneIndexSettingsStore.current().onlyWhileCharging
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(RECHECK_DELAY_SECONDS)
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, null)
    }

    actual fun cancelAll() {
        BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(RCLONE_INDEX_TASK_ID)
    }

    // The queue runs while the app is open. When the user leaves, iOS may give a processing task: ask for one now
    // (the 24-hour request is replaced; runCheck books the next day again). Without one the queue waits for the app.
    actual fun ensureRunning() {
        val request = BGProcessingTaskRequest(identifier = RCLONE_INDEX_TASK_ID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        request.earliestBeginDate = null
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, null)
    }

    actual fun stopRunning() {
        // The 24-hour recheck stays booked; only a request made for a queue is replaced by it.
        schedule("")
    }

    private fun runCheck(task: BGProcessingTask) {
        // The next day is booked first, so a run that is cut short still has a successor.
        val next = BGProcessingTaskRequest(identifier = RCLONE_INDEX_TASK_ID)
        next.requiresNetworkConnectivity = true
        next.requiresExternalPower = RcloneIndexSettingsStore.current().onlyWhileCharging
        next.earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(RECHECK_DELAY_SECONDS)
        BGTaskScheduler.sharedScheduler.submitTaskRequest(next, null)

        val completion = Completion(task)
        val job = scope.launch {
            // Wi-Fi only: iOS has no "unmetered" requirement, so the run is skipped while the connection is
            // expensive (cellular, personal hotspot). The monitor behind isOnWifi reports a moment after it starts.
            if (RcloneIndexSettingsStore.current().wifiOnly) {
                DownloadNetworkGuard.isOnWifi()
                delay(NETWORK_PROBE_MS)
                if (!DownloadNetworkGuard.isOnWifi()) {
                    completion.finish(true)
                    return@launch
                }
            }
            val remotes = RcloneLibrary.selectedRemotesForIndex()
            val finished = withTimeoutOrNull(RCLONE_INDEX_BACKGROUND_BUDGET_MS * 3) { RcloneIndexing.recheckDue(remotes) }
            completion.finish(finished == true)
        }
        task.expirationHandler = {
            // The run lives in RcloneIndexing's own scope: cancelling only the waiter would leave it going (checkpoint kept).
            RcloneIndexing.stopAll()
            job.cancel()
            completion.finish(false)
        }
    }

    /** setTaskCompleted may be called once; the run and the expiration handler race for it. */
    private class Completion(private val task: BGProcessingTask) {
        private val lock = SynchronizedObject()
        private var done = false

        fun finish(success: Boolean) {
            val first = synchronized(lock) {
                val was = done
                done = true
                !was
            }
            if (first) task.setTaskCompletedWithSuccess(success)
        }
    }
}

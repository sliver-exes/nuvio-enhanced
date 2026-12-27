package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import com.nuvio.app.features.downloads.DownloadsStoragePlatform
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGProcessingTask
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoThermalStateFair
import platform.Foundation.NSProcessInfoThermalStateNominal
import platform.Foundation.NSProcessInfoThermalStateSerious
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.lowPowerModeEnabled
import platform.Foundation.thermalState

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
                runChunk(processing)
            }
        }
    }

    private fun request(afterSeconds: Double?): BGProcessingTaskRequest {
        val request = BGProcessingTaskRequest(identifier = RCLONE_INDEX_TASK_ID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = RcloneIndexSettingsStore.current().onlyWhileCharging
        request.earliestBeginDate = afterSeconds?.let { NSDate.dateWithTimeIntervalSinceNow(it) }
        return request
    }

    // iOS keeps one pending request per identifier, so this replaces the earlier one. It is the same for every remote.
    actual fun schedule(remote: String) {
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request(RECHECK_DELAY_SECONDS), null)
    }

    actual fun cancelAll() {
        BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(RCLONE_INDEX_TASK_ID)
    }

    // The queue runs while the app is open, on the slow lane. When the user leaves, iOS may give a processing task:
    // ask for one now (the 24-hour request is replaced; the chunk books what comes next). Without one the queue
    // waits for the app.
    actual fun ensureRunning() {
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request(null), null)
    }

    actual fun stopRunning() {
        // The 24-hour recheck stays booked; only a request made for a queue is replaced by it.
        schedule("")
    }

    private fun runChunk(task: BGProcessingTask) {
        // The next day is booked first, so a chunk that is cut short still has a successor.
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request(RECHECK_DELAY_SECONDS), null)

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
            if (remotes.isEmpty()) {
                completion.finish(true)
                return@launch
            }
            when (RcloneIndexing.runChunk(remotes, RCLONE_INDEX_CHUNK_MS)) {
                ChunkOutcome.Done -> completion.finish(true)
                ChunkOutcome.More -> {
                    BGTaskScheduler.sharedScheduler.submitTaskRequest(request(RCLONE_INDEX_NEXT_CHUNK_MS / 1000.0), null)
                    completion.finish(true)
                }
                ChunkOutcome.Paused, ChunkOutcome.Failed -> {
                    BGTaskScheduler.sharedScheduler.submitTaskRequest(request(RCLONE_INDEX_RETRY_MS / 1000.0), null)
                    completion.finish(false)
                }
            }
        }
        task.expirationHandler = {
            // The run lives in RcloneIndexing's own scope: cancelling only the waiter would leave it going (checkpoint kept).
            RcloneIndexing.pauseQuiet()
            job.cancel()
            BGTaskScheduler.sharedScheduler.submitTaskRequest(request(RCLONE_INDEX_NEXT_CHUNK_MS / 1000.0), null)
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

/** The device half of the index gate on iPhone: thermal state, Low Power Mode (iOS's battery-low gate) and free storage. */
internal actual object RcloneIndexEnvironment {
    actual fun read(): IndexConditions {
        val info = NSProcessInfo.processInfo
        // The state is its own type on iOS; the gate rule works on the numbers of NSProcessInfoThermalState.
        val thermalLevel = when (info.thermalState) {
            NSProcessInfoThermalStateNominal -> 0L
            NSProcessInfoThermalStateFair -> 1L
            NSProcessInfoThermalStateSerious -> 2L
            else -> 3L
        }
        val stats = runCatching { DownloadsStoragePlatform.internalVolumeStats() }.getOrNull()
        return IndexConditions(
            thermalHot = IndexGateLogic.iosThermalHot(thermalLevel),
            batterySaver = info.lowPowerModeEnabled,
            batteryLow = false,
            storageLow = stats?.let { IndexGateLogic.storageLow(it.freeBytes, it.totalBytes) } == true,
        )
    }
}

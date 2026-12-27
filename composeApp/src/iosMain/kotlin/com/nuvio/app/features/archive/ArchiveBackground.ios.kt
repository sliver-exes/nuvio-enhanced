package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGProcessingTask
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

private const val ARCHIVE_TASK_ID = "com.nuvio.app.archive-extract"
private const val EARLIEST_START_SECONDS = 60.0
private const val POLL_MS = 2_000L

/** Called once from the app delegate before launch finishes: iOS only accepts a task handler registered then. */
fun registerArchiveTask() = ArchiveBackground.register()

@OptIn(ExperimentalForeignApi::class)
internal actual object ArchiveBackground {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var registered = false

    fun register() {
        if (registered) return
        registered = true
        BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(ARCHIVE_TASK_ID, null) { task ->
            val processing = task as? BGProcessingTask
            if (processing == null) task?.setTaskCompletedWithSuccess(false) else runTask(processing)
        }
    }

    actual fun schedule() {
        val request = BGProcessingTaskRequest(identifier = ARCHIVE_TASK_ID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(EARLIEST_START_SECONDS)
        // One pending request per identifier: this replaces an earlier one.
        BGTaskScheduler.sharedScheduler.submitTaskRequest(request, null)
    }

    private fun runTask(task: BGProcessingTask) {
        val completion = Completion(task)
        val job = scope.launch {
            // Reload the downloads (their queue restarts archive downloads) and the stored extractions.
            DownloadsRepository.ensureLoaded()
            ArchiveJobs.resumePending()
            delay(POLL_MS)
            while (ArchiveJobs.runningCount() > 0 || ArchiveStreamDownloads.runningCount() > 0) delay(POLL_MS)
            completion.finish(true)
        }
        task.expirationHandler = {
            // Cut short: what is stored resumes at the next run; book that run now.
            schedule()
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

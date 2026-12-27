package com.nuvio.app.features.rclone

/**
 * The 24-hour index recheck that runs while the app is closed. Android: WorkManager periodic work, one unique job
 * per remote, needing a network and a battery that is not low. iPhone: one BGProcessingTask that needs a network
 * (iOS decides when it runs, so the app also rechecks when it opens and the index is older than a day).
 */
internal expect object RcloneIndexBackground {
    /** Makes sure the recheck for [remote] is scheduled. Calling it again changes nothing. */
    fun schedule(remote: String)

    fun cancelAll()

    /**
     * Keeps the index queue alive while the app is not on screen. Called whenever the queue gets work; calling it
     * again changes nothing. Android: a foreground WorkManager worker with a notification (remote, files so far,
     * Stop). iPhone: a processing task request that iOS starts when it allows (the queue also runs while the app
     * is open).
     */
    fun ensureRunning()

    /** The queue was stopped or ran dry: the notification and the worker go away. */
    fun stopRunning()
}

/** How long one background run may work before it asks to be continued from its checkpoint. */
internal const val RCLONE_INDEX_BACKGROUND_BUDGET_MS = 9 * 60 * 1000L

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
}

/** How long one background run may work before it asks to be continued from its checkpoint. */
internal const val RCLONE_INDEX_BACKGROUND_BUDGET_MS = 9 * 60 * 1000L

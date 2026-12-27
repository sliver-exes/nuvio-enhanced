package com.nuvio.app.features.archive

/**
 * Lets archive work continue after the app is left. iOS books a BGProcessingTask that relaunches the app,
 * reloads the downloads and restarts what was running ([ArchiveJobs.resumePending] and the archive
 * downloads of the queue); Android has nothing to book, its extraction restarts when the app opens again.
 */
internal expect object ArchiveBackground {
    /** Books (or keeps booked) a background run; called whenever archive work starts. */
    fun schedule()
}

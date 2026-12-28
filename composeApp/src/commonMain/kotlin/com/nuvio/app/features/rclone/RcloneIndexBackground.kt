package com.nuvio.app.features.rclone

/**
 * The index recheck that runs while the app is closed, quietly: no notification, no foreground service. Work comes in
 * resumable chunks of at most [RCLONE_INDEX_CHUNK_MS] ([RcloneIndexing.runChunk]), each ending at a database
 * checkpoint, and runs only while the device allows it ([RcloneIndexGate]). Android: WorkManager unique work that
 * needs a network, a battery that is not low and storage that is not low; a chunk that has more to do queues the next
 * one, a held chunk is retried with a backoff. iPhone: BGProcessingTask with the same chunks (iOS decides when it
 * runs, so the app also rechecks when it opens, on the same slow lane).
 */
internal expect object RcloneIndexBackground {
    /** Makes sure the recheck for [remote] is scheduled. Calling it again changes nothing. */
    fun schedule(remote: String)

    fun cancelAll()

    /** Keeps the queue going while the app is not on screen. Called whenever the queue gets work; calling it again changes nothing. */
    fun ensureRunning()

    /** The queue was stopped by the user: the background work goes away. */
    fun stopRunning()
}

/** The longest one background chunk works before it stops at its checkpoint (WorkManager allows 10 minutes). */
internal const val RCLONE_INDEX_CHUNK_MS = 8 * 60 * 1000L

/** The wait before the next chunk of a run that is not finished. */
internal const val RCLONE_INDEX_NEXT_CHUNK_MS = 5 * 60 * 1000L

/** The wait before a chunk is tried again after the device held it or it failed. */
internal const val RCLONE_INDEX_RETRY_MS = 15 * 60 * 1000L

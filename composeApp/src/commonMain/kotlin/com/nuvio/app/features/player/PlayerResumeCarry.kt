package com.nuvio.app.features.player

/**
 * The position a replacement source should continue from, or null while the resume seek of the
 * current one has not been reached yet. Before that the snapshot only holds 0 (or belongs to an
 * older playback), and the saved resume point must stay as it is.
 */
internal fun reachedPositionMs(
    initialSeekApplied: Boolean,
    snapshotIsForActivePlayback: Boolean,
    snapshotPositionMs: Long,
): Long? =
    if (initialSeekApplied && snapshotIsForActivePlayback) snapshotPositionMs.coerceAtLeast(0L) else null

internal fun PlayerScreenRuntime.reachedPositionMs(): Long? =
    reachedPositionMs(
        initialSeekApplied = initialSeekApplied,
        snapshotIsForActivePlayback = playbackSnapshotKey == activePlaybackKey,
        snapshotPositionMs = playbackSnapshot.positionMs,
    )

/** Starts the next source at [positionMs]; null leaves the pending resume position and fraction alone. */
internal fun PlayerScreenRuntime.continueFrom(positionMs: Long?) {
    if (positionMs == null) return
    activeInitialPositionMs = positionMs
    activeInitialProgressFraction = null
}

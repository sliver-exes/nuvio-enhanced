package com.nuvio.app.features.player

internal enum class PlaybackBufferPlatform { Android, Ios }

/**
 * Memory the player may spend on read-ahead.
 *
 * [offHeapBytes] is the budget for native caches (libmpv demuxer cache, Android native read-ahead).
 * [onHeapBytes] is the most an on-heap buffer (ExoPlayer allocator) may take.
 */
internal data class PlaybackBufferBudget(
    val offHeapBytes: Long,
    val onHeapBytes: Long,
)

private const val MIB = 1024L * 1024L
private const val GIB = 1024L * MIB

internal fun playbackBufferBudget(
    totalRamBytes: Long,
    heapMaxBytes: Long,
    platform: PlaybackBufferPlatform,
): PlaybackBufferBudget {
    val offHeap = when (platform) {
        PlaybackBufferPlatform.Android -> when {
            totalRamBytes <= 6 * GIB -> 256 * MIB
            totalRamBytes <= 8 * GIB -> 512 * MIB
            else -> GIB
        }
        PlaybackBufferPlatform.Ios -> when {
            totalRamBytes <= 4 * GIB + 512 * MIB -> 96 * MIB
            totalRamBytes >= 8 * GIB -> 256 * MIB
            else -> 128 * MIB
        }
    }
    return PlaybackBufferBudget(
        offHeapBytes = offHeap,
        onHeapBytes = (heapMaxBytes / 3L).coerceAtLeast(0L),
    )
}

/**
 * Largest custom target buffer the iOS Buffer page offers: the default read-ahead budget for the device's RAM
 * tier, in steps of 50 MB and never below 100 MB.
 */
internal fun iosTargetBufferLimitMb(totalRamBytes: Long): Int {
    val budgetMb = playbackBufferBudget(totalRamBytes, heapMaxBytes = 0L, platform = PlaybackBufferPlatform.Ios)
        .offHeapBytes / MIB
    return (budgetMb.toInt() / 50 * 50).coerceAtLeast(100)
}

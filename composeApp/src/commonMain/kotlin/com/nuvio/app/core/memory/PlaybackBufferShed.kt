package com.nuvio.app.core.memory

import kotlin.concurrent.Volatile

/** Below this much memory still available device-wide, a playback is treated as under memory pressure. */
internal const val LOW_AVAILABLE_MEMORY_MB = 300

/** [availableMb] is the system's figure; null (the platform cannot tell) is never pressure. */
internal fun isLowAvailableMemory(availableMb: Int?): Boolean =
    availableMb != null && availableMb < LOW_AVAILABLE_MEMORY_MB

/** How much media a shed player keeps buffered ahead of the playhead, in microseconds. */
internal const val SHED_BUFFER_US = 8_000_000L

/**
 * Whether the player may keep reading ahead. [delegateWants] is the normal load control's answer;
 * once the buffer has been shed, reading stops as soon as [SHED_BUFFER_US] (at playback speed) is
 * buffered, so the buffer drains as the video plays instead of growing back to its target.
 */
internal fun shedAwareContinueLoading(
    shed: Boolean,
    bufferedDurationUs: Long,
    playbackSpeed: Float,
    delegateWants: Boolean,
): Boolean {
    if (!delegateWants) return false
    if (!shed) return true
    val bufferedPlayoutUs = if (playbackSpeed > 0f) (bufferedDurationUs / playbackSpeed).toLong() else bufferedDurationUs
    return bufferedPlayoutUs < SHED_BUFFER_US
}

/**
 * The player buffer step of the memory-pressure response, next to the shader steps in
 * [PlaybackShaderGuard]. It lasts for one playback.
 */
internal object PlaybackBufferShed {
    @Volatile
    var isShed: Boolean = false
        private set

    /** Returns true when this call is the one that shed the buffer. */
    fun engage(): Boolean {
        if (isShed) return false
        isShed = true
        return true
    }

    fun reset() {
        isShed = false
    }
}

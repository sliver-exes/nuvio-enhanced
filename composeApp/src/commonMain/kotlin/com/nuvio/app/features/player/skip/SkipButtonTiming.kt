package com.nuvio.app.features.player.skip

import kotlin.math.roundToLong

/** The skip button goes away this long before its segment ends, so it never lingers into the next scene. */
internal const val SKIP_BUTTON_END_GUARD_MS = 1_000L

/** Seconds as reported by a provider to the player's millisecond clock, rounded rather than truncated. */
internal fun secondsToMs(seconds: Double): Long = (seconds * 1000.0).roundToLong()

private fun SkipInterval.isIntroLike(): Boolean =
    when (type.lowercase()) {
        "intro", "op", "mixed-op" -> true
        else -> false
    }

/** First position at which the button may show: the segment start, shifted by the user's intro offset. */
internal fun SkipInterval.buttonShowMs(offsetSeconds: Int): Long {
    val startMs = secondsToMs(startTime)
    if (!isIntroLike() || offsetSeconds == 0) return startMs
    val latestMs = maxOf(startMs, secondsToMs(endTime) - SKIP_BUTTON_END_GUARD_MS)
    return (startMs + offsetSeconds * 1_000L).coerceIn(0L, latestMs)
}

/** Position from which the button is gone again: [SKIP_BUTTON_END_GUARD_MS] before the segment end. */
internal fun SkipInterval.buttonHideMs(): Long =
    maxOf(secondsToMs(startTime), secondsToMs(endTime) - SKIP_BUTTON_END_GUARD_MS)

internal fun SkipInterval.isSkipButtonWindow(positionMs: Long, offsetSeconds: Int): Boolean =
    positionMs >= buttonShowMs(offsetSeconds) && positionMs < buttonHideMs()

/**
 * Where a tapped or automatic skip lands: [SKIP_BUTTON_END_GUARD_MS] before [endMs], so the scene
 * that follows is not clipped. Never before the segment start, and never behind [currentMs].
 */
internal fun skipSeekTargetMs(endMs: Long, startMs: Long, currentMs: Long): Long =
    maxOf(endMs - SKIP_BUTTON_END_GUARD_MS, startMs, currentMs)

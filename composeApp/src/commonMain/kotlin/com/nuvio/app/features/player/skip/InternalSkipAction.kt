package com.nuvio.app.features.player.skip

import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration

internal data class InternalSkipAction(
    val targetMs: Long,
    val skipsToPostCredits: Boolean,
    val segmentStartMs: Long,
) {
    /**
     * The position to seek to. A target at the end of the file is only kept inside the media;
     * every other target lands [SKIP_BUTTON_END_GUARD_MS] early (see [skipSeekTargetMs]).
     */
    fun seekTargetMs(currentMs: Long, durationMs: Long): Long {
        val lastMs = if (durationMs > 0L) durationMs - 1 else Long.MAX_VALUE
        if (targetMs >= lastMs) return lastMs
        return skipSeekTargetMs(targetMs, segmentStartMs, currentMs).coerceAtMost(lastMs)
    }
}

internal fun SkipInterval.internalSkipAction(
    intervals: List<SkipInterval>,
    durationMs: Long = 0L,
): InternalSkipAction? {
    if (isShortPlaceholderDuration(durationMs)) return null
    val normalizedType = type.trim().lowercase()
    if (normalizedType == "post-credits") return null
    val isMovieCredits = normalizedType == "movie-credits"
    // Episode providers may use Double.MAX_VALUE as an open-ended segment sentinel.
    if (isMovieCredits && !hasValidSeekTimes()) return null
    // Repository intervals (including post-credits) remain intact for external players.
    val canHavePostCredits = isMovieCredits || normalizedType in PlayerNextEpisodeRules.OUTRO_SEGMENT_TYPES
    val scene = if (canHavePostCredits) {
        intervals.filter {
            it.type.trim().lowercase() == "post-credits" && it.hasValidSeekTimes() &&
                it.startTime >= endTime &&
                (durationMs <= 0L || it.startTime < durationMs / 1000.0)
        }.minByOrNull { it.startTime }
    } else null
    val hasPostCreditsTail = canHavePostCredits && hasValidSeekTimes() && durationMs > 0L &&
        durationMs - secondsToMs(endTime) > POST_CREDITS_GAP_MS
    return InternalSkipAction(
        targetMs = secondsToMs(scene?.startTime ?: endTime),
        skipsToPostCredits = scene != null || hasPostCreditsTail,
        segmentStartMs = secondsToMs(startTime),
    )
}

private const val POST_CREDITS_GAP_MS = 5_000L

private fun SkipInterval.hasValidSeekTimes(): Boolean =
    startTime.isFinite() && endTime.isFinite() && startTime >= 0 && endTime > startTime &&
        endTime * 1000.0 < Long.MAX_VALUE.toDouble()

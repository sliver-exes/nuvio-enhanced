package com.nuvio.app.features.player

const val DEFAULT_NEXT_EPISODE_COUNTDOWN_SECONDS = 10
const val MIN_NEXT_EPISODE_COUNTDOWN_SECONDS = 5
const val MAX_NEXT_EPISODE_COUNTDOWN_SECONDS = 30

internal const val MANUAL_NEXT_EPISODE_COUNTDOWN_SECONDS = 3

/** Without outro data the card shows in the last 30 seconds. */
const val DEFAULT_NEXT_EPISODE_TAIL_MINUTES = 0.5f

internal const val NEXT_EPISODE_SHRUNK_VIDEO_SCALE = 0.36f

/**
 * Seconds left on the card countdown when auto-play is ready to switch. Time already spent
 * finding a source counts against the countdown, but at least one second is always shown.
 */
internal fun nextEpisodeCountdownStartSeconds(totalSeconds: Int, elapsedMs: Long): Int {
    val total = totalSeconds.coerceIn(MIN_NEXT_EPISODE_COUNTDOWN_SECONDS, MAX_NEXT_EPISODE_COUNTDOWN_SECONDS)
    return (total - (elapsedMs / 1_000L).toInt()).coerceIn(1, total)
}

/** The video moves to a corner while the next-episode card is up, until it ends or is dismissed. */
internal fun shouldShrinkVideoForNextEpisode(
    cardVisible: Boolean,
    hasNextEpisode: Boolean,
    isEnded: Boolean,
    stillWatchingPrompt: Boolean,
    controlsLocked: Boolean,
    folded: Boolean,
): Boolean = cardVisible && hasNextEpisode && !isEnded && !stillWatchingPrompt && !controlsLocked && !folded

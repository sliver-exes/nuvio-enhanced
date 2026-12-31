package com.nuvio.app.features.player.skip

import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.time.isEpisodeReleaseAired
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration

object PlayerNextEpisodeRules {

    fun resolveNextEpisode(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
    ): MetaVideo? {
        if (currentSeason == null || currentEpisode == null) return null
        val sortedEpisodes = videos
            .filter { it.season != null && it.episode != null }
            .sortedWith(
                compareBy<MetaVideo> { it.season ?: Int.MAX_VALUE }
                    .thenBy { it.episode ?: Int.MAX_VALUE }
            )

        val currentIndex = sortedEpisodes.indexOfFirst {
            it.season == currentSeason && it.episode == currentEpisode
        }
        if (currentIndex < 0) return null
        return sortedEpisodes.getOrNull(currentIndex + 1)
    }

    fun shouldShowNextEpisodeCard(
        positionMs: Long,
        durationMs: Long,
        skipIntervals: List<SkipInterval>,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
    ): Boolean {
        if (isShortPlaceholderDuration(durationMs)) return false
        val outroSegments = skipIntervals.filter {
            it.type in OUTRO_SEGMENT_TYPES &&
                (durationMs <= 0L || it.startTime * 1_000.0 < durationMs)
        }

        if (outroSegments.isNotEmpty()) {
            if (durationMs <= 0L) return false

            // Use the same post-credits detection as the skip button so the
            // next-episode card never appears over a known post-credits scene.
            val latestOutro = outroSegments.maxByOrNull { it.endTime }
            val postCreditsScene = latestOutro?.findFollowingPostCreditsScene(skipIntervals, durationMs)

            if (postCreditsScene != null) {
                val sceneEndMs = (postCreditsScene.endTime * 1_000.0).toLong()
                    .coerceAtMost(durationMs)
                val userTriggerMs = userThresholdPositionMs(
                    durationMs, thresholdMode, thresholdPercent, thresholdMinutesBeforeEnd
                )
                val isHeuristic = postCreditsScene.provider == "heuristic"
                // fork:player:heuristic-tail - a heuristic tail (a short preview after the ending) must not hold
                // the card back: show it at the user's trigger point.
                return if (isHeuristic) {
                    positionMs >= userTriggerMs
                } else {
                    positionMs >= maxOf(sceneEndMs, userTriggerMs)
                }
            }

            val latestOutroEndMs = (outroSegments.maxOf { it.endTime } * 1_000.0).toLong()
            val postOutroGapMs = durationMs - latestOutroEndMs

            // Calculate the user's configured threshold as milliseconds from end.
            val userThresholdMs = when (thresholdMode) {
                NextEpisodeThresholdMode.PERCENTAGE -> {
                    val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                    ((1.0 - clampedPercent / 100.0) * durationMs).toLong()
                }
                NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                    val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                    (clampedMinutes * 60_000f).toLong()
                }
            }

            return if (postOutroGapMs > userThresholdMs) {
                when (thresholdMode) {
                    NextEpisodeThresholdMode.PERCENTAGE -> {
                        val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                        (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
                    }
                    NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                        val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                        val remainingMs = durationMs - positionMs
                        remainingMs <= (clampedMinutes * 60_000f).toLong()
                    }
                }
            } else {
                // Outro ends close to the file end — fire at earliest outro start.
                positionMs / 1_000.0 >= outroSegments.minOf { it.startTime }
            }
        }

        // Fallback to the settings threshold when no outro data exists.
        if (durationMs <= 0L) return false
        return when (thresholdMode) {
            NextEpisodeThresholdMode.PERCENTAGE -> {
                val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
            }
            NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                val remainingMs = durationMs - positionMs
                remainingMs <= (clampedMinutes * 60_000f).toLong()
            }
        }
    }

    fun postCreditsSkipStartMs(
        skipIntervals: List<SkipInterval>,
        durationMs: Long,
    ): Long? =
        skipIntervals
            .filter {
                it.startTime.isFinite() &&
                    it.internalSkipAction(skipIntervals, durationMs)?.skipsToPostCredits == true
            }
            .minOfOrNull { (it.startTime * 1_000.0).toLong() }

    /**
     * Whether an episode's release has passed. Zoned timestamps use their exact instant and plain
     * dates mean UTC midnight, like the calendar and the availability badges. Blank or unparseable
     * values count as aired. // fork:player:release-time
     */
    fun hasEpisodeAired(
        raw: String?,
        nowEpochMs: Long = EpisodeReleaseDatePlatform.nowEpochMs(),
    ): Boolean = isEpisodeReleaseAired(raw, nowEpochMs) ?: true

    /**
     * How far a movie is into its ending, for the More Like This card:
     * 0 = not yet, 1 = last 4 minutes, 2 = last 30 seconds, 3 = playback ended.
     * The card shows while the stage is above the one the user last dismissed it at, so a
     * dismissal in the 4-minute window brings it back at 30 seconds, and it always returns
     * when playback really ends. // fork:player:movie-recommendation
     */
    fun movieRecommendationStage(positionMs: Long, durationMs: Long, isEnded: Boolean): Int {
        if (isEnded) return MOVIE_RECOMMENDATION_STAGE_ENDED
        if (durationMs <= 0L) return 0
        val remainingMs = durationMs - positionMs
        return when {
            remainingMs <= MOVIE_RECOMMENDATION_FINAL_MS -> 2
            remainingMs <= MOVIE_RECOMMENDATION_FIRST_MS -> 1
            else -> 0
        }
    }

    /** A card dismissed at [dismissedStage] stays hidden until a later stage is reached. */
    fun movieRecommendationShown(stage: Int, dismissedStage: Int): Boolean = stage > dismissedStage

    const val MOVIE_RECOMMENDATION_STAGE_ENDED = 3
    private const val MOVIE_RECOMMENDATION_FIRST_MS = 4L * 60_000L
    private const val MOVIE_RECOMMENDATION_FINAL_MS = 30_000L

    val OUTRO_SEGMENT_TYPES = setOf("outro", "ed", "mixed-ed")

    private const val POST_CREDITS_GAP_MS = 5_000L

    private fun SkipInterval.findFollowingPostCreditsScene(
        intervals: List<SkipInterval>,
        durationMs: Long,
    ): SkipInterval? {
        if (type !in OUTRO_SEGMENT_TYPES) return null
        val explicit = intervals.filter {
            it.type.trim().lowercase() == "post-credits" &&
                it.startTime.isFinite() && it.endTime.isFinite() &&
                it.startTime >= endTime && it.endTime > it.startTime &&
                (durationMs <= 0L || it.startTime * 1000.0 < durationMs)
        }.minByOrNull { it.startTime }
        if (explicit != null) return explicit
        if (durationMs > 0L) {
            val creditsEndMs = (endTime * 1000.0).toLong()
            val gapMs = durationMs - creditsEndMs
            if (gapMs > POST_CREDITS_GAP_MS) {
                return SkipInterval(
                    startTime = endTime,
                    endTime = durationMs / 1000.0,
                    type = "post-credits",
                    provider = "heuristic",
                )
            }
        }
        return null
    }

    private fun userThresholdPositionMs(
        durationMs: Long,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
    ): Long = when (thresholdMode) {
        NextEpisodeThresholdMode.PERCENTAGE -> {
            val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
            kotlin.math.ceil(durationMs * (clampedPercent / 100.0)).toLong()
        }
        NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
            val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
            durationMs - (clampedMinutes * 60_000f).toLong()
        }
    }
}

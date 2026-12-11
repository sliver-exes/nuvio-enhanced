package com.nuvio.app.features.player

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * mpv audio filters for the audio adjustments of the player. The `volume` property is not used for
 * amplification on iOS: the bridge already keeps `volume` at 100 and moves the user volume through `volume-gain`.
 * A filter string is empty when the adjustment is off, which makes the bridge remove the filter.
 */
internal object PlayerAudioFilters {
    const val AMPLIFICATION_LABEL = "@nuvio_amp"
    const val CENTER_MIX_LABEL = "@nuvio_center"

    /** Gain of [db] decibels followed by the same limiter as the night mode filter, so a boost never clips. */
    fun amplification(db: Int): String {
        val clamped = db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
        if (clamped == AUDIO_AMPLIFICATION_MIN_DB) return ""
        return "$AMPLIFICATION_LABEL:lavfi=[" +
            "volume=${clamped}dB," +
            "alimiter=limit=0.94:attack=1:release=150:level=0" +
            "]"
    }

    /** Stereo downmix with the center channel at [db] decibels, as in the night mode downmix (0 dB is 1.0). */
    fun centerMix(db: Int): String {
        val clamped = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
        if (clamped == 0) return ""
        val level = (10.0.pow(clamped / 20.0) * 10_000).roundToInt() / 10_000.0
        return "$CENTER_MIX_LABEL:lavfi=[aresample=ochl=stereo:clev=$level:slev=0.707]"
    }

    /** Whether a stream with [channelCount] channels is downmixed, so the center level changes what is heard. */
    fun centerMixApplies(channelCount: Int?): Boolean = channelCount != null && channelCount > 2
}

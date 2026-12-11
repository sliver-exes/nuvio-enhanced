package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerAudioFiltersTest {
    @Test
    fun amplificationIsOffAtZeroDb() {
        assertEquals("", PlayerAudioFilters.amplification(0))
        assertEquals("", PlayerAudioFilters.amplification(-5))
    }

    @Test
    fun amplificationBoostsThenLimits() {
        assertEquals(
            "@nuvio_amp:lavfi=[volume=6dB,alimiter=limit=0.94:attack=1:release=150:level=0]",
            PlayerAudioFilters.amplification(6),
        )
    }

    @Test
    fun amplificationClampsToTheSliderRange() {
        assertEquals(
            PlayerAudioFilters.amplification(AUDIO_AMPLIFICATION_MAX_DB),
            PlayerAudioFilters.amplification(AUDIO_AMPLIFICATION_MAX_DB + 20),
        )
    }

    @Test
    fun centerMixIsOffAtZeroDb() {
        assertEquals("", PlayerAudioFilters.centerMix(0))
    }

    @Test
    fun centerMixConvertsDecibelsToALinearLevel() {
        assertEquals(
            "@nuvio_center:lavfi=[aresample=ochl=stereo:clev=1.9953:slev=0.707]",
            PlayerAudioFilters.centerMix(6),
        )
        assertEquals(
            "@nuvio_center:lavfi=[aresample=ochl=stereo:clev=0.3162:slev=0.707]",
            PlayerAudioFilters.centerMix(-10),
        )
    }

    @Test
    fun centerMixLevelStaysInsideTheSwrRange() {
        // libswresample accepts clev from -32 to 32 (options.c); 30 dB is 31.6228.
        assertTrue(PlayerAudioFilters.centerMix(CENTER_MIX_LEVEL_MAX_DB).contains("clev=31.6228"))
        assertEquals(
            PlayerAudioFilters.centerMix(CENTER_MIX_LEVEL_MAX_DB),
            PlayerAudioFilters.centerMix(CENTER_MIX_LEVEL_MAX_DB + 10),
        )
    }

    @Test
    fun centerMixOnlyAppliesToMultichannelAudio() {
        assertFalse(PlayerAudioFilters.centerMixApplies(null))
        assertFalse(PlayerAudioFilters.centerMixApplies(2))
        assertTrue(PlayerAudioFilters.centerMixApplies(6))
    }
}

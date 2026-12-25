package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class AudioDelayResolveTest {

    @Test
    fun savedDelayBeatsStreamHint() {
        assertEquals(-120, resolveAudioDelayMs(saved = -120, streamHint = 300, current = 0, userSet = false))
    }

    @Test
    fun delaySetThisSessionBeatsStreamHint() {
        assertEquals(50, resolveAudioDelayMs(saved = null, streamHint = 300, current = 50, userSet = true))
    }

    @Test
    fun streamHintStartsTheStreamAndIsClamped() {
        assertEquals(300, resolveAudioDelayMs(saved = null, streamHint = 300, current = 0, userSet = false))
        assertEquals(AUDIO_DELAY_MAX_MS, resolveAudioDelayMs(saved = null, streamHint = 999_999, current = 0, userSet = false))
    }

    @Test
    fun noHintFallsBackToZero() {
        assertEquals(0, resolveAudioDelayMs(saved = null, streamHint = null, current = 300, userSet = false))
    }
}

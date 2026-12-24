package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerInfoFormatTest {
    @Test
    fun sampleRates() {
        assertEquals("44.1 kHz", formatSampleRate(44100))
        assertEquals("48 kHz", formatSampleRate(48000))
        assertEquals("22.1 kHz", formatSampleRate(22050))
        assertEquals("800 Hz", formatSampleRate(800))
    }

    @Test
    fun resolutionLabels() {
        assertEquals("4K", resolutionLabel(3840, 2160))
        assertEquals("4K", resolutionLabel(3840, 1600))
        assertEquals("1440p", resolutionLabel(2560, 1440))
        assertEquals("1080p", resolutionLabel(1920, 1080))
        assertEquals("1080p", resolutionLabel(1440, 1080))
        assertEquals("1080p", resolutionLabel(2560, 1080))
        assertEquals("1080p", resolutionLabel(1920, 800))
        assertEquals("720p", resolutionLabel(1280, 720))
        assertEquals("480p", resolutionLabel(854, 480))
        assertEquals("1080p", resolutionLabel(1080, 1920))
        assertEquals("320p", resolutionLabel(480, 320))
    }
}

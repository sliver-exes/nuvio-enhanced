package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartStreamQualityTest {
    private fun stream(description: String) = StreamItem(
        name = "Stream",
        url = "https://example.test/x.mkv",
        description = description,
        addonName = "Test",
        addonId = "test",
    )

    @Test fun `a 2_0 GB size is not read as stereo audio`() {
        assertFalse(SmartAudio.STEREO in SmartStreamQuality.read(stream("1080p 2.0 GB")).audio)
    }

    @Test fun `a real stereo tag is still read`() {
        assertTrue(SmartAudio.STEREO in SmartStreamQuality.read(stream("1080p AAC 2.0 3.4 GB")).audio)
    }
}

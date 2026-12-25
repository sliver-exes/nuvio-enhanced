package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamAudioDelayHintTest {

    @Test
    fun `addon streams carry the audio delay hint when present`() {
        val streams = StreamParser.parse(
            payload = """
                {"streams": [
                  {"url": "https://a/1.mkv", "behaviorHints": {"audioDelayMs": -250}},
                  {"url": "https://a/2.mkv", "behaviorHints": {"audioDelayMs": "400"}},
                  {"url": "https://a/3.mkv"}
                ]}
            """.trimIndent(),
            addonName = "Addon",
            addonId = "addon",
        )

        assertEquals(-250, streams[0].behaviorHints.audioDelayMs)
        assertEquals(400, streams[1].behaviorHints.audioDelayMs)
        assertNull(streams[2].behaviorHints.audioDelayMs)
    }
}

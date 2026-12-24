package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalResumePositionTest {
    @Test
    fun storedPositionWins() {
        assertEquals(90_000L, externalResumePositionMs(90_000L, 0.5f, 3_600_000L))
    }

    @Test
    fun fractionAndDurationGiveThePosition() {
        assertEquals(1_800_000L, externalResumePositionMs(0L, 0.5f, 3_600_000L))
    }

    @Test
    fun unknownDurationOrBadFractionStaysAtStart() {
        assertEquals(0L, externalResumePositionMs(0L, 0.5f, null))
        assertEquals(0L, externalResumePositionMs(0L, null, 3_600_000L))
        assertEquals(0L, externalResumePositionMs(0L, 1f, 3_600_000L))
    }

    @Test
    fun episodeRuntimeIsPreferredOverTitleRuntime() {
        val meta = MetaDetails(
            id = "tt1", type = "series", name = "Show", runtime = "60",
            videos = listOf(MetaVideo(id = "tt1:1:2", title = "Two", season = 1, episode = 2, runtime = 45)),
        )
        assertEquals(45 * 60_000L, runtimeMsFromMeta(meta, 1, 2))
        assertEquals(60 * 60_000L, runtimeMsFromMeta(meta, 1, 3))
        assertNull(runtimeMsFromMeta(meta.copy(runtime = null), 1, 3))
    }
}

package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.SkipInterval
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalSkipSegmentsJsonTest {

    @Test
    fun openEndedSegmentOmitsEnd() {
        val json = listOf(SkipInterval(1300.0, Double.MAX_VALUE, "ed", "animeskip")).toSkipSegmentsJson()
        val segment = Json.parseToJsonElement(json).jsonArray.single().jsonObject

        assertEquals("1300.0", segment.getValue("start").toString())
        assertFalse("end" in segment)
    }

    @Test
    fun boundedSegmentKeepsEndAndMapsMovieCredits() {
        val json = listOf(SkipInterval(10.0, 90.0, "movie-credits", "introdb")).toSkipSegmentsJson()
        val segment = Json.parseToJsonElement(json).jsonArray.single().jsonObject

        assertEquals("\"end-credits\"", segment.getValue("type").toString())
        assertTrue("end" in segment)
    }
}

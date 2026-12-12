package com.nuvio.app.core.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackAliveRecordTest {
    private val record = PlaybackAliveRecord(
        startedAtEpochMs = 1_000_000L,
        titleId = "tt0944947:1:2",
        engine = "MPVKit",
        videoWidth = 1920,
        videoHeight = 1080,
        enhance = "UpscaleSharpen",
        animePreset = "preset=2 shed=0",
        lastAvailableMb = 612,
        lastSampleEpochMs = 1_090_000L,
    )

    @Test
    fun noRecordMeansTheLastSessionEndedCleanly() {
        assertNull(PlaybackAliveRecord.unexpectedExitMessage(null, 2_000_000L))
        assertNull(PlaybackAliveRecord.unexpectedExitMessage("", 2_000_000L))
        assertNull(PlaybackAliveRecord.unexpectedExitMessage("   ", 2_000_000L))
    }

    @Test
    fun leftoverRecordProducesOneLineWithItsFields() {
        val message = assertNotNull(PlaybackAliveRecord.unexpectedExitMessage(record.encode(), 1_100_000L))
        assertTrue(message.startsWith("previous session ended unexpectedly "), message)
        assertTrue("title=tt0944947:1:2" in message, message)
        assertTrue("engine=MPVKit" in message, message)
        assertTrue("video=1920x1080" in message, message)
        assertTrue("enhance=UpscaleSharpen" in message, message)
        assertTrue("lastAvailableMb=612" in message, message)
        assertTrue("playedForSec=90" in message, message)
        assertTrue("lastSeenSecAgo=10" in message, message)
        assertTrue('\n' !in message)
    }

    @Test
    fun recordWithoutSamplesFallsBackToStartTimeAndUnknownMemory() {
        val fresh = PlaybackAliveRecord(startedAtEpochMs = 5_000L, titleId = "x", engine = "ExoPlayer")
        val message = fresh.describe(nowEpochMs = 8_000L)
        assertTrue("lastAvailableMb=unknown" in message, message)
        assertTrue("playedForSec=0" in message, message)
        assertTrue("lastSeenSecAgo=3" in message, message)
        assertTrue("enhance=-" in message, message)
    }

    @Test
    fun unreadableRecordStillCountsAsUnexpectedExit() {
        assertEquals(
            "previous session ended unexpectedly (details unreadable)",
            PlaybackAliveRecord.unexpectedExitMessage("{not json", 0L),
        )
    }

    @Test
    fun encodeRoundTripsAndToleratesNewFields() {
        val decoded = PlaybackAliveRecord.unexpectedExitMessage(record.encode().dropLast(1) + ""","future":1}""", 1_100_000L)
        assertTrue(decoded!!.contains("title=tt0944947:1:2"), decoded)
    }
}

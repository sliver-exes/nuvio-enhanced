package com.nuvio.app.features

import com.nuvio.app.features.archive.guardedArchiveProbe
import com.nuvio.app.features.collection.backupUnreadableCollectionsPayload
import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.debrid.DebridStreamMinimumQuality
import com.nuvio.app.features.debrid.DebridStreamMetadata
import com.nuvio.app.features.debrid.DebridStreamPreferences
import com.nuvio.app.features.details.calculateAge
import com.nuvio.app.features.livetv.isEpgTextTruncated
import com.nuvio.app.features.party.PartyChatPayload
import com.nuvio.app.features.party.nextPartySyncCursor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FixesBatch413aTest {
    @Test
    fun archiveProbeTurnsNetworkFailureIntoNull() = runTest {
        assertNull(guardedArchiveProbe<String> { throw RuntimeException("Server did not return the requested range") })
        assertEquals("ok", guardedArchiveProbe { "ok" })
        assertFailsWith<CancellationException> { guardedArchiveProbe<String> { throw CancellationException("stop") } }
    }

    @Test
    fun ageUsesTheGivenToday() {
        assertEquals(40, calculateAge("1986-04-04", null, today = "2026-12-27"))
        assertEquals(39, calculateAge("1986-12-28", null, today = "2026-12-27"))
        assertEquals(41, calculateAge("1986-04-04", null, today = "2027-04-04"))
        assertEquals(30, calculateAge("1950-06-01", "1980-06-02", today = "2026-12-27"))
        assertNull(calculateAge("bad", null, today = "2026-12-27"))
    }

    @Test
    fun defaultPreferencesWithoutLegacyFiltersStayDefault() {
        val cleared = DebridSettings(streamPreferences = DebridStreamPreferences())
        assertEquals(DebridStreamPreferences(), DebridStreamMetadata.effectivePreferences(cleared))
        val legacy = cleared.copy(streamMinimumQuality = DebridStreamMinimumQuality.P1080)
        assertTrue(DebridStreamMetadata.effectivePreferences(legacy) != DebridStreamPreferences())
    }

    @Test
    fun truncatedGuideTextIsDetected() {
        assertTrue(isEpgTextTruncated("<tv>\n...[truncated]"))
        assertFalse(isEpgTextTruncated("<tv></tv>"))
    }

    @Test
    fun chatCursorOnlyFollowsFetchedHistory() {
        fun msg(id: Long) = PartyChatPayload(id = id, memberId = "m", body = "x")
        assertEquals(149L, nextPartySyncCursor(null, listOf(msg(120), msg(149))))
        assertEquals(149L, nextPartySyncCursor(149L, emptyList()))
        assertEquals(149L, nextPartySyncCursor(149L, listOf(msg(100))))
    }

    @Test
    fun unreadableCollectionsAreBackedUpOnce() {
        var stored: String? = null
        assertTrue(backupUnreadableCollectionsPayload("[{bad", { stored }, { stored = it }))
        assertFalse(backupUnreadableCollectionsPayload("[{second", { stored }, { stored = it }))
        assertEquals("[{bad", stored)
    }
}

package com.nuvio.app.features.archive

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArchiveStreamTest {
    @Test
    fun growingOutputServesWhatIsWrittenThenTheEnd() {
        val growing = GrowingArchiveOutput(MemoryArchiveOutput(), expectedLength = 100)
        val data = patternBytes(100, 12)
        growing.write(data, 0, 60)
        assertEquals(60L, growing.written)
        val buffer = ByteArray(100)
        // Asks for 100 bytes, gets the 60 that exist without waiting.
        assertEquals(60, growing.readAtWaiting(0, buffer, 0, 100))
        assertContentEquals(data.copyOfRange(0, 60), buffer.copyOfRange(0, 60))
        growing.write(data, 60, 40)
        growing.finish()
        assertEquals(40, growing.readAtWaiting(60, buffer, 0, 100))
        assertEquals(-1, growing.readAtWaiting(100, buffer, 0, 10))
        assertTrue(growing.done)
    }

    @Test
    fun aClosedGrowingOutputReleasesWaitingReaders() {
        val growing = GrowingArchiveOutput(MemoryArchiveOutput(), expectedLength = 100)
        growing.close()
        assertEquals(-1, growing.readAtWaiting(10, ByteArray(10), 0, 10))
    }

    @Test
    fun zipPlanKeepsZipFormatAndOldJsonReadsAsZip() {
        val zip = buildZip(listOf(storedEntry("Movie.mkv", patternBytes(5000, 3))))
        val plan = assertNotNull(peekVideoPlan(MemoryArchiveSource(zip)))
        assertEquals(ArchiveFormat.Zip, plan.format)
        val json = Json { ignoreUnknownKeys = true }
        val roundTrip = json.decodeFromString<ArchiveVideoPlan>(json.encodeToString(plan))
        assertEquals(plan, roundTrip)
        // A plan stored before the format field existed has no "format" key.
        val old = json.encodeToString(plan).replace(Regex(",?\"format\":\"[A-Za-z0-9]+\""), "")
        assertEquals(ArchiveFormat.Zip, json.decodeFromString<ArchiveVideoPlan>(old).format)
    }

    @Test
    fun plansOfUnknownDataAreNull() {
        assertNull(peekVideoPlan(MemoryArchiveSource(patternBytes(5000, 1))))
    }

    @Test
    fun persistedJobsRoundTrip() {
        val json = Json
        val job = PersistedArchiveJob("d1", "Title", "file:///a.zip", 2)
        assertEquals(job, json.decodeFromString<PersistedArchiveJob>(json.encodeToString(job)))
    }
}

package com.nuvio.app.features.archive

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ArchiveFixes411Test {
    private val none: (String) -> Boolean = { false }

    @Test
    fun unpackedVideoNeverTakesTheArchiveName() {
        // Saved names the old rule returned unchanged: no archive extension, or already the video's extension.
        assertEquals("Movie.2020.1080p.mkv", uniqueExtractedName("Movie.2020.1080p", "Folder/Movie.mkv", none))
        assertEquals("x (2).mkv", uniqueExtractedName("x.mkv", "inner.mkv", none))
        assertEquals("X (2).mkv", uniqueExtractedName("X.MKV", "inner.mkv", none))
        assertEquals("file.dat.mp4", uniqueExtractedName("file.dat", "a.mp4", none))
        for ((saved, entry) in listOf("Movie.2020.1080p" to "a.mkv", "x.mkv" to "a.mkv", "file.dat" to "a.dat", "Hope.zip" to "a.mkv")) {
            assertNotEquals(saved.lowercase(), uniqueExtractedName(saved, entry, none).lowercase())
        }
    }

    @Test
    fun usualNameIsKeptAndClashesGetANumber() {
        assertEquals("Hope_my5.mkv", uniqueExtractedName("Hope_my5.zip", "Folder/Hope.2024.mkv", none))
        assertEquals("Hope_my5.mp4", uniqueExtractedName("Hope_my5.zip", "Hope.mp4", none))
        val taken = setOf("Hope.mkv", "Hope (2).mkv")
        assertEquals("Hope (3).mkv", uniqueExtractedName("Hope.zip", "a.mkv") { it in taken })
    }

    @Test
    fun twoEpisodesOfOnePackDoNotShareAName() {
        val used = mutableSetOf<String>()
        val first = uniqueExtractedName("Pack.zip", "e1.mkv") { it in used }.also { used += it }
        val second = uniqueExtractedName("Pack.zip", "e2.mkv") { it in used }
        assertNotEquals(first, second)
    }

    @Test
    fun committedVideoNeedsTheFullEntrySize() {
        assertTrue(isCommittedVideo(1_000L, 1_000L))
        assertFalse(isCommittedVideo(999L, 1_000L))
        assertFalse(isCommittedVideo(null, 1_000L))
    }

    @Test
    fun archiveIsDeletedOnlyAfterTheRecordTookTheVideo() {
        assertTrue(shouldDeleteArchive(adopted = true, videoUri = "file:///a/x.mkv", archiveUri = "file:///a/x.zip", deleteSetting = true))
        // No record found (another profile, deleted): both files stay.
        assertFalse(shouldDeleteArchive(adopted = false, videoUri = "file:///a/x.mkv", archiveUri = "file:///a/x.zip", deleteSetting = true))
        // Never the video itself, and never when the setting is off.
        assertFalse(shouldDeleteArchive(adopted = true, videoUri = "file:///a/x.zip", archiveUri = "file:///a/x.zip", deleteSetting = true))
        assertFalse(shouldDeleteArchive(adopted = true, videoUri = "file:///a/x.mkv", archiveUri = "file:///a/x.zip", deleteSetting = false))
    }

    @Test
    fun rejectedLinkExpiresAndIsKeyedByUrl() {
        val rejected = RejectedLinks(ttlMs = 60_000L)
        rejected.add("https://h/a.zip", nowMs = 1_000L)
        assertTrue(rejected.contains("https://h/a.zip", 30_000L))
        assertFalse(rejected.contains("https://h/b.zip", 30_000L))
        // A failure from a moment ago does not stay for the session.
        assertFalse(rejected.contains("https://h/a.zip", 61_000L))
        assertFalse(rejected.contains("https://h/a.zip", 62_000L))
    }
}

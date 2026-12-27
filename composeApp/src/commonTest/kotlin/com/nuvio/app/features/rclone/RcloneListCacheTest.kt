package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private class MemoryStore : RcloneTextStore {
    val files = HashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

class RcloneListCacheTest {
    private val store = MemoryStore()
    private var clock = 1_000_000L
    private val cache = RcloneListCache(store, { clock }, namespace = "g1")
    private val folder = RcloneFolder(
        folders = listOf("Season 1"),
        videos = listOf(RcloneVideo("a.mkv", 42)),
        subtitles = listOf("a.en.srt"),
    )

    @Test
    fun aListingComesBackWithItsAge() {
        cache.write("box", "Movies", folder)
        clock += 60_000
        val cached = assertNotNull(cache.read("box", "Movies"))
        assertEquals(60_000L, cached.ageMs)
        assertEquals(listOf("Season 1"), cached.folder.folders)
        assertEquals(RcloneVideo("a.mkv", 42), cached.folder.videos.single())
        assertEquals(listOf("a.en.srt"), cached.folder.subtitles)
    }

    @Test
    fun theFilesOfAListingSurviveTheCache() {
        val withFiles = RcloneFolder(
            folders = emptyList(), videos = listOf(RcloneVideo("a.mkv", 42)), subtitles = emptyList(),
            files = listOf(RcloneFile("a.mkv", 42, 5L), RcloneFile("b.txt", 1, 0L)),
        )
        cache.write("box", "F", withFiles)
        assertEquals(withFiles.files, assertNotNull(cache.read("box", "F")).folder.files)
        // A file written before files were kept reads as "unknown", not as "empty".
        cache.write("box", "G", folder)
        assertNull(assertNotNull(cache.read("box", "G")).folder.files)
    }

    @Test
    fun aListingExpiresAfterFifteenMinutes() {
        cache.write("box", "", folder)
        clock += 15 * 60_000 - 1
        assertNotNull(cache.read("box", ""))
        clock += 1
        assertNull(cache.read("box", ""))
    }

    @Test
    fun remotesAndPathsDoNotShareFiles() {
        cache.write("box", "a", folder)
        assertNull(cache.read("box", "b"))
        assertNull(cache.read("other", "a"))
        assertNotEquals(cache.fileFor("box", "a"), cache.fileFor("box", "b"))
        assertNotEquals(cache.fileFor("box", "a"), cache.fileFor("other", "a"))
    }

    @Test
    fun aNewConfigGenerationOrphansTheOldFiles() {
        cache.write("box", "a", folder)
        val next = RcloneListCache(store, { clock }, namespace = "g2")
        assertNull(next.read("box", "a"))
    }

    @Test
    fun corruptAndForeignFilesReadAsAMiss() {
        store.files[cache.fileFor("box", "a")] = "{not json"
        assertNull(cache.read("box", "a"))
        cache.write("box", "b", folder)
        store.files[cache.fileFor("box", "a")] = store.files.getValue(cache.fileFor("box", "b"))
        assertNull(cache.read("box", "a"))
    }

    @Test
    fun aFileFromTheFutureIsNotTrusted() {
        cache.write("box", "a", folder)
        clock -= 5_000
        assertNull(cache.read("box", "a"))
    }

    @Test
    fun theHashIsTheKnownFnv1aValue() {
        assertEquals("af63dc4c8601ec8c", RcloneListCache.fnv1a64("a"))
        assertEquals("cbf29ce484222325", RcloneListCache.fnv1a64(""))
    }
}

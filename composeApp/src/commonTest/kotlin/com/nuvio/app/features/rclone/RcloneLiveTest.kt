package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneLiveTest {
    // ---- the decision

    @Test
    fun aFolderThatWasNotListedOkIsLive() {
        // never listed, pending and skipped folders all read as "not listed"; a remote that was never indexed too
        assertTrue(RcloneLiveLogic.useLive(folderListed = false))
    }

    @Test
    fun aFolderListedOkIsReadFromTheIndex() {
        assertFalse(RcloneLiveLogic.useLive(folderListed = true))
    }

    @Test
    fun theUsersRefreshAlwaysAsksTheRemote() {
        assertTrue(RcloneLiveLogic.useLive(folderListed = true, force = true))
    }

    @Test
    fun aLiveListingBecomesIndexRowsOfEveryKind() {
        val listing = RcloneFolder(
            folders = listOf("Sub"),
            videos = listOf(RcloneVideo("Film.2019.1080p.mkv", 5), RcloneVideo("Film.2019.1080p.mkv", 5)),
            subtitles = listOf("Film.2019.1080p.en.srt"),
            images = listOf("poster.jpg"),
            nfos = listOf("movie.nfo"),
        )
        val rows = RcloneLiveLogic.entriesFor("Movies", listing)
        assertEquals(
            listOf("Movies/Film.2019.1080p.mkv", "Movies/Film.2019.1080p.en.srt", "Movies/poster.jpg", "Movies/movie.nfo"),
            rows.map { it.path },
        )
        assertEquals(listOf(INDEX_KIND_VIDEO, INDEX_KIND_SUBTITLE, INDEX_KIND_OTHER, INDEX_KIND_OTHER), rows.map { it.kind })
        assertTrue(rows.first().title!!.startsWith("Film"))
        assertEquals(2019, rows.first().year)
    }

    @Test
    fun aLiveListingWritesEveryFileThroughWithItsListedTime() {
        val listing = RcloneFolder(
            folders = emptyList(),
            videos = listOf(RcloneVideo("Film.2019.mkv", 10)),
            subtitles = emptyList(),
            files = listOf(
                RcloneFile("Film.2019.mkv", 10, 1_700_000_000_000L),
                RcloneFile("Film.2019.en.srt", 3, 1_700_000_001_000L),
                RcloneFile("readme.txt", 2, 1_700_000_002_000L),
                RcloneFile("data.bin", 1, 0L),
            ),
        )
        val rows = RcloneLiveLogic.entriesFor("Movies", listing)
        assertEquals(
            listOf("Movies/Film.2019.mkv", "Movies/Film.2019.en.srt", "Movies/readme.txt", "Movies/data.bin"),
            rows.map { it.path },
        )
        assertEquals(listOf(INDEX_KIND_VIDEO, INDEX_KIND_SUBTITLE, INDEX_KIND_OTHER, INDEX_KIND_OTHER), rows.map { it.kind })
        assertEquals(listOf(1_700_000_000_000L, 1_700_000_001_000L, 1_700_000_002_000L, 0L), rows.map { it.modTimeMs })
        assertEquals(2019, rows.first().year)
    }

    @Test
    fun failedLiveCallFallsBackToIndexRowsOnlyWhenThereAreSome() {
        assertTrue(RcloneLiveLogic.fallBackToIndex(indexHasRows = true))
        assertFalse(RcloneLiveLogic.fallBackToIndex(indexHasRows = false))
    }

    // ---- live sorting

    private fun listing(folders: List<String>, videos: List<Pair<String, Long>>) =
        RcloneFolder(folders, videos.map { RcloneVideo(it.first, it.second) }, emptyList())

    @Test
    fun foldersAndVideosAreInNaturalOrderLikeTheIndex() {
        val view = RcloneLiveLogic.view(
            "gd", "Shows",
            listing(listOf("Season 10", "season 2", "Season 1"), listOf("ep10.mkv" to 1L, "Ep2.mkv" to 2L, "ep1.mkv" to 3L)),
            emptyList(),
        )
        assertEquals(listOf("Season 1", "season 2", "Season 10"), view.folders)
        assertEquals(listOf("ep1.mkv", "Ep2.mkv", "ep10.mkv"), view.videos.map { it.name })
        assertEquals(listOf("Shows/ep1.mkv", "Shows/Ep2.mkv", "Shows/ep10.mkv"), view.videos.map { it.path })
        assertEquals("gd", view.liveFrom)
        assertFalse(view.hasMore)
    }

    @Test
    fun liveVideosAreParsedLikeIndexedOnes() {
        val view = RcloneLiveLogic.view("gd", "", listing(emptyList(), listOf("Show.Name.S02E05.1080p.mkv" to 5L)), emptyList())
        val hit = view.videos.single()
        assertEquals(2, hit.season)
        assertEquals(5, hit.episode)
        assertEquals(5L, hit.size)
        assertEquals("Show.Name.S02E05.1080p.mkv", hit.path)
    }

    @Test
    fun excludedFoldersAndFilesAreLeftOut() {
        val view = RcloneLiveLogic.view(
            "gd", "A",
            listing(listOf("skip", "keep"), listOf("x.mkv" to 1L)),
            listOf("A/skip", "A/x.mkv"),
        )
        assertEquals(listOf("keep"), view.folders)
        assertTrue(view.videos.isEmpty())
    }

    @Test
    fun duplicateNamesCollapse() {
        val view = RcloneLiveLogic.view("gd", "", listing(listOf("a", "a"), listOf("v.mkv" to 1L, "v.mkv" to 1L)), emptyList())
        assertEquals(1, view.folders.size)
        assertEquals(1, view.videos.size)
    }

    // ---- the cache

    private fun view(tag: String) = CloudFolderView(listOf(tag), emptyList(), liveFrom = "gd")

    @Test
    fun cacheKeepsTheMostRecentlyUsedEntries() {
        val cache = RcloneLiveCache(capacity = 3)
        cache.put("gd", "a", view("a"))
        cache.put("gd", "b", view("b"))
        cache.put("gd", "c", view("c"))
        assertEquals(listOf("a"), cache.get("gd", "a")?.folders) // a is now the newest
        cache.put("gd", "d", view("d")) // b is the oldest and goes
        assertNull(cache.get("gd", "b"))
        assertEquals(3, cache.size)
        assertEquals(listOf("a"), cache.get("gd", "a")?.folders)
        assertEquals(listOf("c"), cache.get("gd", "c")?.folders)
    }

    @Test
    fun cacheKeysCoverRemoteAndPath() {
        val cache = RcloneLiveCache()
        cache.put("gd", "a", view("gd-a"))
        cache.put("db", "a", view("db-a"))
        assertEquals(listOf("gd-a"), cache.get("gd", "a")?.folders)
        assertEquals(listOf("db-a"), cache.get("db", "a")?.folders)
        assertNull(cache.get("gd", ""))
    }

    @Test
    fun peekDoesNotRefreshAnEntryAndClearEmpties() {
        val cache = RcloneLiveCache(capacity = 2)
        cache.put("gd", "a", view("a"))
        cache.put("gd", "b", view("b"))
        cache.peek("gd", "a")
        cache.put("gd", "c", view("c")) // a is still the oldest
        assertNull(cache.get("gd", "a"))
        cache.clear()
        assertEquals(0, cache.size)
    }

    @Test
    fun defaultCapacityIs64() {
        val cache = RcloneLiveCache()
        for (i in 0 until 70) cache.put("gd", "f$i", view("f$i"))
        assertEquals(64, cache.size)
        assertNull(cache.get("gd", "f0"))
        assertEquals(listOf("f69"), cache.get("gd", "f69")?.folders)
    }

    @Test
    fun openedFileFindsItsListingRowElseBuildsOneFromTheName() {
        RcloneLive.cache.clear()
        val ref = RcloneItemRef("gd", "Movies/Film.2019.mkv")
        assertEquals(-1L, RcloneLive.hitFor(ref).size)
        RcloneLive.cache.put("gd", "Movies", RcloneLiveLogic.view("gd", "Movies", listing(emptyList(), listOf("Film.2019.mkv" to 99L)), emptyList()))
        assertEquals(99L, RcloneLive.hitFor(ref).size)
        assertEquals("Film.2019.mkv", RcloneLive.hitFor(ref).name)
        RcloneLive.cache.clear()
    }
}

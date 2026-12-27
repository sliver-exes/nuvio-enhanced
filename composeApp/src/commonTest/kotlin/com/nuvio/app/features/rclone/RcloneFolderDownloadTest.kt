package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneFolderDownloadTest {
    private fun hit(path: String, size: Long = 100L, remote: String = "r") =
        IndexHit(remote, path, path.substringAfterLast('/'), size, null, null, null, null, "")

    private val show = listOf(
        hit("Show/Season 10/Show S10E01.mkv"),
        hit("Show/Season 2/Show S02E02.mkv"),
        hit("Show/Season 2/Show S02E01.mkv"),
        hit("Show/Season 1/Show S01E10.mkv"),
        hit("Show/Season 1/Show S01E02.mkv"),
        hit("Show/Season 1/Show S01E01.mkv"),
        hit("Show/Extras/Trailer.mkv", size = 50L),
        hit("Other/Movie.mkv"),
    )

    @Test
    fun filesComeInNaturalOrderAcrossSeasonFolders() {
        val plan = RcloneFolderDownloadLogic.select(show, "Show", includeSubfolders = true, blockedVideoIds = emptySet())
        assertEquals(
            listOf(
                "Show/Extras/Trailer.mkv",
                "Show/Season 1/Show S01E01.mkv",
                "Show/Season 1/Show S01E02.mkv",
                "Show/Season 1/Show S01E10.mkv",
                "Show/Season 2/Show S02E01.mkv",
                "Show/Season 2/Show S02E02.mkv",
                "Show/Season 10/Show S10E01.mkv",
            ),
            plan.files.map { it.path },
        )
    }

    @Test
    fun otherFoldersAreNeverIncluded() {
        val plan = RcloneFolderDownloadLogic.select(show, "Show", true, emptySet())
        assertTrue(plan.files.none { it.path.startsWith("Other/") })
        // a folder whose name only starts with the same letters is not inside it
        val near = RcloneFolderDownloadLogic.select(listOf(hit("Show 2/a.mkv"), hit("Show/b.mkv")), "Show", true, emptySet())
        assertEquals(listOf("Show/b.mkv"), near.files.map { it.path })
    }

    @Test
    fun withoutSubfoldersOnlyTheFilesRightInTheFolderCount() {
        val flat = listOf(hit("Show/a.mkv"), hit("Show/Season 1/b.mkv"))
        val plan = RcloneFolderDownloadLogic.select(flat, "Show", includeSubfolders = false, blockedVideoIds = emptySet())
        assertEquals(listOf("Show/a.mkv"), plan.files.map { it.path })
    }

    @Test
    fun filesAlreadyDownloadedOrQueuedAreSkippedAndNotCounted() {
        val blocked = setOf(RclonePaths.videoId("r", "Show/Season 1/Show S01E01.mkv"))
        val all = RcloneFolderDownloadLogic.select(show, "Show", true, emptySet())
        val plan = RcloneFolderDownloadLogic.select(show, "Show", true, blocked)
        assertEquals(1, plan.skipped)
        assertEquals(all.count - 1, plan.count)
        assertEquals(all.totalBytes - 100L, plan.totalBytes)
        assertTrue(plan.files.none { it.path.endsWith("S01E01.mkv") })
    }

    @Test
    fun theSizeIsTheSumOfKnownSizesAndUnknownOnesAreCounted() {
        val plan = RcloneFolderDownloadLogic.select(listOf(hit("A/a.mkv", 10), hit("A/b.mkv", -1), hit("A/c.mkv", 5)), "A", true, emptySet())
        assertEquals(15L, plan.totalBytes)
        assertEquals(1, plan.unknownSizes)
    }

    @Test
    fun duplicatesOfOneFileCountOnce() {
        val plan = RcloneFolderDownloadLogic.select(listOf(hit("A/a.mkv"), hit("A/a.mkv")), "A", true, emptySet())
        assertEquals(1, plan.count)
    }

    @Test
    fun theRootFolderTakesEverythingOfTheRemote() {
        val plan = RcloneFolderDownloadLogic.select(show, "", true, emptySet())
        assertEquals(show.size, plan.count)
        assertEquals(1, RcloneFolderDownloadLogic.select(listOf(hit("a.mkv"), hit("x/b.mkv")), "", false, emptySet()).count)
    }

    @Test
    fun moreThanFiveHundredVideosIsLarge() {
        val many = (1..501).map { hit("Big/e$it.mkv") }
        assertTrue(RcloneFolderDownloadLogic.select(many, "Big", true, emptySet()).large)
        assertFalse(RcloneFolderDownloadLogic.select(many.take(500), "Big", true, emptySet()).large)
    }

    @Test
    fun spaceIsShortOnlyWhenTheKnownTotalExceedsWhatIsFree() {
        assertTrue(RcloneFolderDownloadLogic.spaceShort(totalBytes = 10, freeBytes = 5))
        assertFalse(RcloneFolderDownloadLogic.spaceShort(totalBytes = 5, freeBytes = 5))
        assertFalse(RcloneFolderDownloadLogic.spaceShort(totalBytes = 0, freeBytes = 0))
        assertFalse(RcloneFolderDownloadLogic.spaceShort(totalBytes = 10, freeBytes = -1))
    }
}

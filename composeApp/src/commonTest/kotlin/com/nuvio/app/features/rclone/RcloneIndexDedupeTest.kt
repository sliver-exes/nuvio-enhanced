package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class RcloneIndexDedupeTest {
    private fun hit(remote: String, path: String, size: Long) =
        IndexHit(remote, path, path.substringAfterLast('/'), size, null, null, null, null, "")

    @Test
    fun theSameNameAndSizeOnTwoRemotesShowsOnceOnTheFirstActiveRemote() {
        val upstream = hit("pb-drop", "Movies/Film.mkv", 100)
        val combined = hit("Nuvio", "movies/Film.mkv", 100)
        val kept = RcloneIndexDedupe.byNameAndSize(listOf(upstream, combined), listOf("Nuvio", "pb-drop"))
        assertEquals(1, kept.size)
        assertSame(combined, kept.single())
        // The first active remote wins whatever the order of the hits.
        assertSame(upstream, RcloneIndexDedupe.byNameAndSize(listOf(combined, upstream), listOf("pb-drop", "Nuvio")).single())
    }

    @Test
    fun aDifferentSizeOrNameIsAnotherFileAndOrderHolds() {
        val a = hit("r1", "a/Film.mkv", 100)
        val b = hit("r2", "b/Film.mkv", 101)
        val c = hit("r2", "b/Other.mkv", 100)
        val dup = hit("r2", "c/Film.mkv", 100)
        assertEquals(listOf(a, b, c), RcloneIndexDedupe.byNameAndSize(listOf(a, b, c, dup), listOf("r1", "r2")))
    }

    @Test
    fun twoCopiesOnOneRemoteKeepTheFirstAndAnUnknownRemoteLoses() {
        val first = hit("r1", "x/Film.mkv", 5)
        val second = hit("r1", "y/Film.mkv", 5)
        assertSame(first, RcloneIndexDedupe.byNameAndSize(listOf(first, second), listOf("r1")).single())
        val stranger = hit("zz", "z/Film.mkv", 5)
        assertSame(first, RcloneIndexDedupe.byNameAndSize(listOf(stranger, first), listOf("r1")).single())
    }
}

package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals

class RcloneIndexAcrossRemotesTest {
    private fun hit(remote: String, path: String, size: Long) =
        IndexHit(remote, path, path.substringAfterLast('/'), size, null, null, null, null, "")

    @Test
    fun sameNameAndSizeInTwoFoldersOfOneRemoteKeepsBoth() {
        val a = hit("r1", "Show/Season 1/Episode 01.mkv", 1)
        val b = hit("r1", "Show/Season 2/Episode 01.mkv", 1)
        assertEquals(listOf(a, b), RcloneIndexDedupe.acrossRemotes(listOf(a, b), listOf("r1")))
    }

    @Test
    fun theSameFileOnTwoRemotesKeepsTheFirstActiveRemote() {
        val upstream = hit("pb-drop", "Movies/Film.mkv", 100)
        val combined = hit("Nuvio", "movies/Film.mkv", 100)
        assertEquals(listOf(upstream), RcloneIndexDedupe.acrossRemotes(listOf(combined, upstream), listOf("pb-drop", "Nuvio")))
    }
}

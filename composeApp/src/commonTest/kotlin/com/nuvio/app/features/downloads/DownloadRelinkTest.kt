package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ExtractedVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadRelinkTest {
    private fun item(id: String, uri: String?, fileName: String = "$id.mkv", status: DownloadStatus = DownloadStatus.Completed) =
        DownloadItem(
            id = id, contentType = "movie", parentMetaId = id, parentMetaType = "movie", videoId = id,
            title = id, streamTitle = "", providerName = "", sourceUrl = "https://e.com/$id",
            fileName = fileName, status = status, localFileUri = uri, downloadedBytes = 10L, totalBytes = 10L,
            createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
        )

    private val tree = "content://com.android.externalstorage.documents/tree/primary%3AMovies/document/primary%3AMovies%2F"

    @Test
    fun repointedRecordMatchesANormalFinishedOneInShape() {
        val normal = item("n", tree + "n.mkv", "n.mkv")
        val archived = item("h", tree + "Hope.zip", "Hope.zip")
        val video = ExtractedVideo(tree + "Hope.mkv", "Hope.mkv", 14_300L)
        val repointed = archived.repointedTo(video, 99L)
        assertEquals(DownloadStatus.Completed, repointed.status)
        // Same kind of uri as a normal download: a document uri inside the same tree.
        assertEquals(normal.localFileUri!!.substringBefore("Movies%2F"), repointed.localFileUri!!.substringBefore("Movies%2F"))
        assertEquals(video.uri, repointed.localFileUri)
        assertEquals(14_300L, repointed.downloadedBytes)
        assertEquals(14_300L, repointed.totalBytes)
        // The name follows the video, so a moved app container still finds it by name (iOS resolves by file name).
        assertEquals("Hope.mkv", repointed.fileName)
        assertFalse(repointed.extracting)
    }

    @Test
    fun candidatesFollowTheArchiveName() {
        val names = extractedVideoNameCandidates("Hope.zip")
        assertTrue("Hope.mkv" in names && "Hope.mp4" in names)
        assertTrue(names.all { it.startsWith("Hope.") && !it.endsWith(".zip") })
        assertEquals(emptyList(), extractedVideoNameCandidates("Hope.mkv"))
        assertEquals(emptyList(), extractedVideoNameCandidates("Hope"))
    }

    @Test
    fun oneMissingFileIsNotALostFolder() {
        val good = item("a", tree + "a.mkv")
        val broken = item("b", tree + "B.zip", "B.zip")
        val all = listOf(good, broken)
        val resolves = { i: DownloadItem -> i.id == "a" }
        assertFalse(folderAccessLost(broken, all, resolves))
        assertFalse(folderAccessLost(good, all, resolves))
    }

    @Test
    fun noRecordReadableMeansLostFolder() {
        val a = item("a", tree + "a.mkv")
        val b = item("b", tree + "b.mkv")
        assertTrue(folderAccessLost(a, listOf(a, b)) { false })
    }

    @Test
    fun privateFilesAreNeverAFolderProblem() {
        val local = item("l", "file:///data/l.mkv")
        assertFalse(folderAccessLost(local, listOf(local)) { false })
    }

    private fun sibling(name: String, size: Long, folder: String = "file:///a/") = com.nuvio.app.features.archive.SiblingFile(folder + name, name, size)

    @Test
    fun relinkNeedsTheRecordsSizeAndAFileNoOneOwns() {
        val siblings = listOf(sibling("Show.mkv", 500L), sibling("Show.mp4", 999L))
        // The size matches and nobody owns it.
        assertEquals("Show.mkv", pickRelink("Show.zip", 500L, siblings, emptySet(), emptySet())?.name)
        // Another record owns that file (by uri, or by name): no link.
        assertEquals(null, pickRelink("Show.zip", 500L, siblings, setOf("file:///a/Show.mkv"), emptySet()))
        assertEquals(null, pickRelink("Show.zip", 500L, siblings, emptySet(), setOf("Show.mkv")))
        // A different size, or no known size: left unlinked.
        assertEquals(null, pickRelink("Show.zip", 600L, siblings, emptySet(), emptySet()))
        assertEquals(null, pickRelink("Show.zip", 400L, siblings, emptySet(), emptySet()))
        assertEquals(null, pickRelink("Show.zip", null, siblings, emptySet(), emptySet()))
    }

    @Test
    fun relinkMatchesTheHopeRecordThatHoldsTheArchiveSize() {
        val archive = 15_456_437_879L
        val video = 15_454_078_965L
        val siblings = listOf(sibling("Hope.mkv", video), sibling("Hope.nfo", 1_000L))
        // A 4.1.0 record that lost its link holds the archive's size; the video is just under it.
        assertEquals("Hope.mkv", pickRelink("Hope.zip", archive, siblings, emptySet(), emptySet())?.name)
        assertTrue(sizeFitsRecord(video, archive))
        // A record that kept the video's own size matches exactly; bigger than the archive, or under 95%, does not.
        assertTrue(sizeFitsRecord(video, video))
        assertFalse(sizeFitsRecord(archive + 1, archive))
        assertFalse(sizeFitsRecord(archive / 100 * 94, archive))
    }

    @Test
    fun deletingAnUnpackRemovesOnlyTheVideoTheJobMade() {
        val siblings = listOf(
            sibling("Hope.zip", 100L), sibling("Hope.mkv", 90L), sibling("Hope.mkv.part", 10L), sibling("Other.mkv", 5L),
        )
        val gone = com.nuvio.app.features.archive.jobOutputsToRemove(siblings, "Hope.mkv", "file:///a/Hope.zip", emptySet()).map { it.name }
        assertEquals(listOf("Hope.mkv", "Hope.mkv.part"), gone)
        // A file another record owns stays.
        val owned = com.nuvio.app.features.archive.jobOutputsToRemove(siblings, "Hope.mkv", "file:///a/Hope.zip", setOf("file:///a/Hope.mkv")).map { it.name }
        assertEquals(listOf("Hope.mkv.part"), owned)
        // Never the archive itself, even if the names collide.
        assertEquals(emptyList(), com.nuvio.app.features.archive.jobOutputsToRemove(siblings, "Hope.zip", "file:///a/Hope.zip", emptySet()))
    }

    @Test
    fun foldersPausedForAccessStartAgainOnlyWhenItIsBack() {
        val paused = item("p", null, status = DownloadStatus.Paused).copy(errorMessage = DOWNLOAD_FOLDER_UNAVAILABLE)
        val plain = item("q", null, status = DownloadStatus.Paused)
        assertEquals(listOf("p"), folderPausedToResume(listOf(paused, plain), folderAvailable = true))
        assertEquals(emptyList(), folderPausedToResume(listOf(paused, plain), folderAvailable = false))
    }
}

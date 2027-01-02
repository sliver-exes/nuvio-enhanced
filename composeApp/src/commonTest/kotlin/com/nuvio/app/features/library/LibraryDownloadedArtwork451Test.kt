package com.nuvio.app.features.library

import com.nuvio.app.features.downloads.DownloadArtworkBackfill
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.ResolvedArtwork
import com.nuvio.app.features.thumbs.frameRecordFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Hotfix 4.5.1 (issue 451 item 27): what the Library > Downloaded grid reads from a record. */
class LibraryDownloadedArtwork451Test {
    private fun record(
        id: String,
        metaId: String = "browser:$id",
        poster: String? = null,
        file: String? = "content://dl/$id.mkv",
        status: DownloadStatus = DownloadStatus.Completed,
        updated: Long = 0L,
    ) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = metaId, parentMetaType = "movie", videoId = metaId,
        title = "Kill.Boksoon.2023.2160p", streamTitle = "Kill.Boksoon.2023.2160p.mkv", providerName = "Browser",
        sourceUrl = "https://e.com/$id", fileName = "$id.mkv", localFileUri = file, status = status, poster = poster,
        createdAtEpochMs = 0L, updatedAtEpochMs = updated,
    )

    private fun sections(items: List<DownloadItem>) =
        buildDownloadedSections(emptyList(), emptyList(), items) { null }.flatMap { it.items }

    @Test
    fun aRecordThatGetsItsPosterLaterShowsItOnTheNextBuild() {
        val old = record("a")
        assertNull(sections(listOf(old)).single().poster)
        val filled = DownloadArtworkBackfill.merge(old, ResolvedArtwork("https://img/kb.jpg", null, null))
        assertEquals("https://img/kb.jpg", sections(listOf(filled)).single().poster)
    }

    @Test
    fun aBlankStoredPosterDoesNotHideTheRecordsPoster() {
        val items = listOf(record("a", metaId = "tt1"), record("b", metaId = "tt1", poster = "https://img/p.jpg"))
        val offline = com.nuvio.app.features.downloads.StoredOfflineMeta(showId = "tt1", title = "T", poster = "")
        val built = buildDownloadedSections(emptyList(), emptyList(), items) { offline }.flatMap { it.items }
        assertEquals("https://img/p.jpg", built.single().poster, "any record of the title may carry the poster")
    }

    @Test
    fun theGridFrameComesFromAFinishedFileOfTheCard() {
        val items = listOf(
            record("a", metaId = "browser:a", file = "content://dl/a.mkv"),
            record("b", metaId = "browser:b", status = DownloadStatus.Downloading),
            record("c", metaId = "browser:c", file = null),
        )
        assertEquals("a", items.frameRecordFor("browser:a")?.id)
        assertNull(items.frameRecordFor("browser:b"), "a file still coming down has no frame")
        assertNull(items.frameRecordFor("browser:c"), "no file, no frame")
        assertNull(items.frameRecordFor("tt-none"))
    }

    @Test
    fun theNewestFileOfATitleGivesTheFrame() {
        val items = listOf(record("old", metaId = "tt1", updated = 1L), record("new", metaId = "tt1", updated = 5L))
        assertEquals("new", items.frameRecordFor("tt1")?.id)
    }
}

package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibrarySyncKey
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RclonePlaylistRefs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryLocalOnlyIdsTest {
    private val fileId = RcloneItemRef("r", "Films/Alpha (2001).mkv").encode()
    private val seriesId = RclonePlaylistRefs.folderRef("r", "Show", null, hinted = true).encode()

    private fun item(id: String) = LibraryItem(id = id, type = "movie", name = id, savedAtEpochMs = 1L)

    @Test
    fun cloudIdsStayOnTheDeviceCatalogueIdsSync() {
        assertTrue(isLocalOnlyLibraryId(fileId))
        assertTrue(isLocalOnlyLibraryId(seriesId))
        assertFalse(isLocalOnlyLibraryId("tt0133093"))
        assertFalse(isLocalOnlyLibraryId("tmdb:603"))
    }

    @Test
    fun theServerPushDropsCloudItemsAndKeepsTheRest() {
        val items = listOf(item(fileId), item("tt0133093"), item(seriesId), item("tmdb:603"))
        assertEquals(listOf("tt0133093", "tmdb:603"), items.syncableToServer().map { it.id })
    }

    @Test
    fun theServerDeleteDropsCloudKeysAndKeepsTheRest() {
        val keys = listOf(LibrarySyncKey(fileId, "movie"), LibrarySyncKey("tt0133093", "movie"), LibrarySyncKey(seriesId, "series"))
        assertEquals(listOf("tt0133093"), keys.syncableKeysToServer().map { it.contentId })
    }
}

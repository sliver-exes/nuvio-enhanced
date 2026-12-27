package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RcloneLoneChildTest {
    private fun view(vararg folders: String) = CloudFolderView(folders.toList(), emptyList())

    @Test
    fun nuvioPbDropHoldingOnlyPbDropOpensTheInnerFolder() {
        // The screenshot: Cloud > Nuvio > pb-drop lists "1 folder": pb-drop.
        assertEquals("pb-drop", RcloneLoneChild.of("Nuvio/pb-drop", view("pb-drop")))
    }

    @Test
    fun otherLayoutsAreLeftAlone() {
        assertNull(RcloneLoneChild.of("Nuvio/pb-drop", view("Movies")))
        assertNull(RcloneLoneChild.of("Nuvio/pb-drop", view("pb-drop", "Movies")))
        assertNull(RcloneLoneChild.of("Nuvio/pb-drop", CloudFolderView(listOf("pb-drop"), emptyList(), hasMore = true)))
        assertNull(RcloneLoneChild.of("", view("pb-drop")))
    }

    @Test
    fun backSkipsAMergedLevel() {
        val merged = setOf("Nuvio/pb-drop/pb-drop")
        assertEquals("Nuvio", RcloneLoneChild.upFrom("Nuvio/pb-drop/pb-drop", merged))
        assertEquals("Nuvio/pb-drop", RcloneLoneChild.upFrom("Nuvio/pb-drop/pb-drop", emptySet()))
    }
}

class RcloneUnindexedLiveTest {
    @Test
    fun anEmptyIndexReadIsCheckedLiveBeforeSayingNoVideos() {
        assertEquals(true, RcloneLiveLogic.retryLive(CloudFolderView(emptyList(), emptyList())))
        assertEquals(false, RcloneLiveLogic.retryLive(CloudFolderView(listOf("a"), emptyList())))
        assertEquals(false, RcloneLiveLogic.retryLive(CloudFolderView(emptyList(), emptyList(), hasMore = true)))
    }

    @Test
    fun anUnlistedFolderIsLive() {
        assertEquals(true, RcloneLiveLogic.useLive(folderListed = false))
    }

    @Test
    fun excludedRowsAreCountedNotLost() {
        val listing = RcloneFolder(folders = listOf("Index", "Other"), videos = emptyList(), subtitles = emptyList())
        val view = RcloneLiveLogic.view("Nuvio", "pb-drop", listing, listOf("pb-drop/Index"))
        assertEquals(listOf("Other"), view.folders)
        assertEquals(1, view.hiddenExcluded)
    }
}

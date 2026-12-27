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

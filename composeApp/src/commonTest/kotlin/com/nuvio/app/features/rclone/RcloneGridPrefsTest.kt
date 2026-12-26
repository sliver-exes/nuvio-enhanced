package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneGridPrefsTest {
    @Test
    fun gridIsTheDefaultAndTheChoiceIsRemembered() {
        assertTrue(RcloneBrowseState().gridView)
        assertTrue(RcloneBrowseCodec.decode(null).gridView)
        // A file written before the toggle existed has no "grid" key: still the grid.
        assertTrue(RcloneBrowseCodec.decode("""{"titles":true}""").gridView)
        val list = RcloneBrowseState(gridView = false)
        val back = RcloneBrowseCodec.decode(RcloneBrowseCodec.encode(list))
        assertFalse(back.gridView)
        assertEquals(list, back)
    }

    @Test
    fun columnsGrowWithTheWidth() {
        assertEquals(2, rcloneGridColumns(360f))
        assertEquals(2, rcloneGridColumns(430f))
        assertEquals(3, rcloneGridColumns(600f))
        assertEquals(5, rcloneGridColumns(840f))
        assertEquals(8, rcloneGridColumns(3000f))
    }
}

package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RcloneIndexRangeTest {
    /** SQLite compares text as UTF-8 bytes, unsigned. */
    private fun compareUtf8(a: String, b: String): Int {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    @Test
    fun theRangeEndIsTheGreatestCharacter() {
        assertEquals(listOf(0xF4, 0x8F, 0xBF, 0xBF), RcloneIndexDb.PATH_RANGE_END.encodeToByteArray().map { it.toInt() and 0xFF })
    }

    @Test
    fun aFolderStartingWithAnEmojiIsInsideTheRange() {
        val prefix = "TV/"
        val end = prefix + RcloneIndexDb.PATH_RANGE_END
        for (name in listOf("🎬 Movies", "Zebra", "￿odd", "plain", "日本語", "👨‍👩‍👧 Family")) {
            val path = prefix + name
            assertTrue(compareUtf8(path, prefix) >= 0, name)
            assertTrue(compareUtf8(path, end) < 0, "$name is below the range end")
        }
        // The old bound, U+FFFF, left an emoji name outside the range.
        assertTrue(compareUtf8(prefix + "🎬 Movies", prefix + "￿") > 0)
        // A path outside the prefix stays outside.
        assertTrue(compareUtf8("TV0/x", end) > 0)
    }
}

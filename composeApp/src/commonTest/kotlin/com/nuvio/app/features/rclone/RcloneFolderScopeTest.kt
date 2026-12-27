package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The folder scope of the SQL searchUnder: a binary range, compared the way SQLite compares text (UTF-8 bytes). */
class RcloneFolderScopeTest {
    private fun compareUtf8(a: String, b: String): Int {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    /** The WHERE of the query: `d.path = folder OR (d.path >= from AND d.path < to)`. */
    private fun inScope(folder: String, path: String): Boolean {
        val (from, to) = RcloneFolderScope.below(folder)
        return path == folder || (compareUtf8(path, from) >= 0 && compareUtf8(path, to) < 0)
    }

    @Test
    fun theBoundsAreThePrefixWithItsSlashAndTheGreatestCodePoint() {
        val (from, to) = RcloneFolderScope.below("Shows")
        assertEquals("Shows/", from)
        assertEquals("Shows/" + RcloneIndexDb.PATH_RANGE_END, to)
    }

    @Test
    fun theFolderItselfAndEverythingBelowItAreInside() {
        for (path in listOf("Shows", "Shows/S1", "Shows/S1/Part 2", "Shows/日本語", "Shows/🎬 Movies", "Shows/￿odd", "Shows/")) {
            assertTrue(inScope("Shows", path), path)
        }
    }

    @Test
    fun aSiblingWithTheSamePrefixIsOutside() {
        for (path in listOf("Shows2", "Shows2/S1", "ShowsX/a", "Show", "Shows0", "Shows.old/a", "Shows-2/a")) {
            assertFalse(inScope("Shows", path), path)
        }
    }

    @Test
    fun caseCountsSoShowsIsNotShows() {
        // SQLite's LIKE ignores ASCII case: 'Shows/%' would have matched this folder. The range does not.
        assertFalse(inScope("Shows", "shows/x"))
        assertFalse(inScope("Shows", "SHOWS"))
        assertTrue(inScope("shows", "shows/x"))
    }

    @Test
    fun noCharacterOfTheNameIsSpecial() {
        // Percent, underscore and backslash are wildcards or the escape of LIKE; here they are plain characters.
        assertTrue(inScope("100%", "100%/a"))
        assertFalse(inScope("100%", "1000/a"))
        assertFalse(inScope("100%", "100/a"))
        assertTrue(inScope("a_b", "a_b/c"))
        assertFalse(inScope("a_b", "axb/c"))
        assertTrue(inScope("a\\b", "a\\b/c"))
        assertFalse(inScope("a\\b", "ab/c"))
        assertTrue(inScope("what [now] ?*", "what [now] ?*/x"))
        assertFalse(inScope("what [now] ?*", "what n/x"))
    }

    @Test
    fun aNestedFolderScopesOnItsOwnBoundary() {
        assertTrue(inScope("TV/Show", "TV/Show/S1"))
        assertFalse(inScope("TV/Show", "TV/Show 2/S1"))
        assertFalse(inScope("TV/Show", "TV"))
    }
}

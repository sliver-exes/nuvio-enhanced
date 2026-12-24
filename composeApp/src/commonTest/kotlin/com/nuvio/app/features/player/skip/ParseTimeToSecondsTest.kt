package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ParseTimeToSecondsTest {
    @Test
    fun colonFormats() {
        assertEquals(84.0, parseTimeToSeconds("1:24"))
        assertEquals(3723.0, parseTimeToSeconds("1:02:03"))
        assertEquals(84.5, parseTimeToSeconds("1:24.5"))
        assertNull(parseTimeToSeconds("1:75"))
    }

    @Test
    fun dotAndCommaSeconds() {
        assertEquals(84.0, parseTimeToSeconds("1.24"))
        assertEquals(1.5, parseTimeToSeconds("1.5"))
        assertEquals(83.5, parseTimeToSeconds("83,5"))
        assertEquals(90.25, parseTimeToSeconds("90.25"))
        assertEquals(12.0, parseTimeToSeconds("12"))
    }

    @Test
    fun rejectsGarbage() {
        assertNull(parseTimeToSeconds(""))
        assertNull(parseTimeToSeconds("abc"))
        assertNull(parseTimeToSeconds("-5"))
    }
}

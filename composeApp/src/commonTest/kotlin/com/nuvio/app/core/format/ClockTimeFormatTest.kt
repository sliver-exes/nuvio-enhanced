package com.nuvio.app.core.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.TimeZone

class ClockTimeFormatTest {

    @Test
    fun `a 12-hour device shows AM and PM`() {
        assertEquals("10:40 PM", formatClockTime(22, 40, use24Hour = false))
        assertEquals("12:00 AM", formatClockTime(0, 0, use24Hour = false))
        assertEquals("12:05 PM", formatClockTime(12, 5, use24Hour = false))
        assertEquals("9:07 AM", formatClockTime(9, 7, use24Hour = false))
        assertEquals("1:00 PM", formatClockTime(13, 0, use24Hour = false))
    }

    @Test
    fun `a 24-hour device shows two-digit hours`() {
        assertEquals("22:40", formatClockTime(22, 40, use24Hour = true))
        assertEquals("00:00", formatClockTime(0, 0, use24Hour = true))
        assertEquals("09:07", formatClockTime(9, 7, use24Hour = true))
    }

    @Test
    fun `a moment in time follows the mode and the zone`() {
        // 2026-12-05T17:10:00Z is 22:40 in India.
        val epochMs = 1_796_490_600_000L
        val india = TimeZone.of("Asia/Kolkata")
        assertEquals("10:40 PM", formatLocalTime(epochMs, use24Hour = false, zone = india))
        assertEquals("22:40", formatLocalTime(epochMs, use24Hour = true, zone = india))
    }
}

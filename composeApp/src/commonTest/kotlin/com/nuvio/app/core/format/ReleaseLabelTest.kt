package com.nuvio.app.core.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseLabelTest {
    private val today = "2026-12-12"

    private fun label(date: String?, status: String? = null) = resolveReleaseLabel(date, status, today)

    @Test
    fun futureDateIsUpcoming() {
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2027, 3, 14)), label("2027-03-14"))
    }

    @Test
    fun todayCountsAsReleased() {
        assertEquals(ReleaseLabel.Released(ReleaseDate(2026, 12, 12)), label("2026-12-12"))
    }

    @Test
    fun tomorrowIsUpcoming() {
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2026, 12, 13)), label("2026-12-13"))
    }

    @Test
    fun pastDateIsReleasedEvenWithStaleStatus() {
        assertEquals(ReleaseLabel.Released(ReleaseDate(2025, 3, 14)), label("2025-03-14", "Planned"))
    }

    @Test
    fun yearOnlyInPastIsReleased() {
        assertEquals(ReleaseLabel.Released(ReleaseDate(2019)), label("2019"))
    }

    @Test
    fun yearOnlyInFutureIsUpcoming() {
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2028)), label("2028"))
    }

    @Test
    fun yearOnlyThisYearWithUnreleasedStatusIsAnnounced() {
        assertEquals(ReleaseLabel.Announced(2026), label("2026", "In Production"))
    }

    @Test
    fun yearOnlyThisYearWithoutStatusIsReleased() {
        assertEquals(ReleaseLabel.Released(ReleaseDate(2026)), label("2026"))
    }

    @Test
    fun openRangeUsesStartYear() {
        assertEquals(ReleaseLabel.Released(ReleaseDate(2025)), label("2025–"))
        assertEquals(ReleaseLabel.Released(ReleaseDate(2025)), label("2025-"))
        assertEquals(ReleaseLabel.Released(ReleaseDate(2021)), label("2021–2028"))
    }

    @Test
    fun futureOpenRangeIsUpcoming() {
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2027)), label("2027–"))
    }

    @Test
    fun yearMonthComparesByMonth() {
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2027, 3)), label("2027-03"))
        assertEquals(ReleaseLabel.Released(ReleaseDate(2026, 12)), label("2026-12"))
        assertEquals(ReleaseLabel.Released(ReleaseDate(2026, 11)), label("2026-11"))
    }

    @Test
    fun placeholderTextIsAnnounced() {
        assertEquals(ReleaseLabel.Announced(null), label("TBA"))
        assertEquals(ReleaseLabel.Announced(null), label(" tbd "))
        assertEquals(ReleaseLabel.Announced(null), label("Coming soon"))
    }

    @Test
    fun missingDateWithUnreleasedStatusIsAnnounced() {
        listOf("Planned", "Rumored", "In Production", "Post Production", "NOT_YET_RELEASED", "upcoming").forEach {
            assertEquals(ReleaseLabel.Announced(null), label(null, it), it)
        }
    }

    @Test
    fun missingDateWithoutStatusIsUnknown() {
        assertEquals(ReleaseLabel.Unknown, label(null))
        assertEquals(ReleaseLabel.Unknown, label("  "))
        assertEquals(ReleaseLabel.Unknown, label(null, "Released"))
        assertEquals(ReleaseLabel.Unknown, label("garbage"))
    }

    @Test
    fun invalidCalendarDateIsRejected() {
        assertNull(parseReleaseDate("2027-02-30"))
        assertNull(parseReleaseDate("2027-13"))
    }

    @Test
    fun mostPreciseCandidateWins() {
        assertEquals(
            ReleaseLabel.Upcoming(ReleaseDate(2027, 3, 14)),
            resolveReleaseLabel(listOf("2027", "2027-03-14", null), null, today),
        )
        assertEquals(
            ReleaseLabel.Released(ReleaseDate(2020)),
            resolveReleaseLabel(listOf(null, "2020"), null, today),
        )
    }

    @Test
    fun isoHelpers() {
        assertEquals("2027-03-14", ReleaseDate(2027, 3, 14).toIsoDateOrNull())
        assertNull(ReleaseDate(2027, 3).toIsoDateOrNull())
    }
}

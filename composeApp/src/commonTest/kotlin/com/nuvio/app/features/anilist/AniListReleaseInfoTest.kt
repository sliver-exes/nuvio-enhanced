package com.nuvio.app.features.anilist

import com.nuvio.app.core.format.ReleaseDate
import com.nuvio.app.core.format.ReleaseLabel
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.releaseLabel
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.releaseLabel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AniListReleaseInfoTest {
    private val today = "2026-12-12"

    private fun media(status: String?, year: Int? = null, month: Int? = null, day: Int? = null) = AniListMedia(
        id = 1,
        status = status,
        startDate = AniListFuzzyDate(year, month, day),
    )

    private fun meta(
        released: String? = null,
        releaseInfo: String? = null,
        status: String? = null,
    ) = MetaDetails(id = "kitsu:1", type = "series", name = "Title", released = released, releaseInfo = releaseInfo, status = status)

    private fun label(meta: MetaDetails, media: AniListMedia) = meta.withAniListRelease(media).releaseLabel(today)

    @Test
    fun notYetReleasedWithoutDateIsAnnounced() {
        assertEquals(ReleaseLabel.Announced(), label(meta(), media("NOT_YET_RELEASED")))
    }

    @Test
    fun notYetReleasedWithFutureDateIsUpcoming() {
        assertEquals(
            ReleaseLabel.Upcoming(ReleaseDate(2027, 4, 5)),
            label(meta(), media("NOT_YET_RELEASED", 2027, 4, 5)),
        )
    }

    @Test
    fun partialFutureDateIsUpcoming() {
        assertEquals(
            ReleaseLabel.Upcoming(ReleaseDate(2027, 4)),
            label(meta(), media("NOT_YET_RELEASED", 2027, 4)),
        )
    }

    @Test
    fun yearOnlyThisYearIsAnnounced() {
        assertEquals(ReleaseLabel.Announced(2026), label(meta(), media("NOT_YET_RELEASED", 2026)))
    }

    @Test
    fun finishedWithPastDateIsReleased() {
        assertEquals(
            ReleaseLabel.Released(ReleaseDate(2019, 10, 3)),
            label(meta(), media("FINISHED", 2019, 10, 3)),
        )
    }

    @Test
    fun finishedKeepsAddonDate() {
        val result = meta(released = "2019-10-01T00:00:00.000Z").withAniListRelease(media("FINISHED", 2019, 10, 3))
        assertEquals("2019-10-01T00:00:00.000Z", result.released)
        assertEquals("FINISHED", result.status)
    }

    @Test
    fun concreteAddonDateIsNeverOverridden() {
        val result = meta(released = "2025-01-02").withAniListRelease(media("NOT_YET_RELEASED", 2027, 4, 5))
        assertEquals("2025-01-02", result.released)
        assertEquals(ReleaseLabel.Released(ReleaseDate(2025, 1, 2)), result.releaseLabel(today))
    }

    @Test
    fun yearOnlyAddonDateGainsPrecisionFromSameYear() {
        val result = meta(releaseInfo = "2027").withAniListRelease(media("NOT_YET_RELEASED", 2027, 4))
        assertEquals("2027-04", result.released)
        assertEquals("2027", result.releaseInfo)
    }

    @Test
    fun differentYearFromAniListIsIgnored() {
        val result = meta(releaseInfo = "2025").withAniListRelease(media("FINISHED", 2026, 3, 1))
        assertNull(result.released)
        assertEquals("2025", result.releaseInfo)
    }

    @Test
    fun dayWithoutMonthFallsBackToYear() {
        assertEquals(ReleaseDate(2027), AniListFuzzyDate(2027, null, 9).toReleaseDate())
        assertNull(AniListFuzzyDate(null, 3, 9).toReleaseDate())
    }

    @Test
    fun unreleasedStatusReplacesOngoingAddonStatus() {
        assertEquals("NOT_YET_RELEASED", meta(status = "Ongoing").withAniListRelease(media("NOT_YET_RELEASED")).status)
        assertEquals("Planned", meta(status = "Planned").withAniListRelease(media("NOT_YET_RELEASED")).status)
        assertEquals("Ongoing", meta(status = "Ongoing").withAniListRelease(media("RELEASING")).status)
    }

    @Test
    fun nothingToFillReturnsSameInstance() {
        val original = meta(released = "2025-01-02", status = "Ended")
        assertEquals(original, original.withAniListRelease(media(null)))
    }

    @Test
    fun posterPreviewFromAniListMediaShowsBadgeLabel() {
        val upcoming = media("NOT_YET_RELEASED", 2027, 4, 5)
        val preview = MetaPreview(
            id = "kitsu:1",
            type = "series",
            name = "Title",
            rawReleaseDate = upcoming.startReleaseDate()?.toIsoString(),
            status = upcoming.status,
        )
        assertEquals(ReleaseLabel.Upcoming(ReleaseDate(2027, 4, 5)), preview.releaseLabel(today))
    }

    private suspend fun slowTmdb(ms: Long) = delay(ms)

    @Test
    fun slowAniListDoesNotDelayPastTheLargerOfTmdbAndBudget() = runTest {
        // TMDB takes 1 s, AniList never answers: result is ready at the 3 s budget, not 1 s + 3 s.
        coroutineScope {
            val aniList = launchAniListRelease(3_000L) { delay(60_000L); media("FINISHED") }
            slowTmdb(1_000L)
            assertNull(aniList.await())
        }
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun slowTmdbHidesTheAniListWait() = runTest {
        coroutineScope {
            val aniList = launchAniListRelease(3_000L) { delay(2_000L); media("FINISHED") }
            slowTmdb(5_000L)
            assertEquals("FINISHED", aniList.await()?.status)
        }
        assertEquals(5_000L, currentTime)
    }

    @Test
    fun lookupFailureYieldsNull() = runTest {
        coroutineScope {
            assertNull(launchAniListRelease(3_000L) { error("boom") }.await())
        }
    }
}

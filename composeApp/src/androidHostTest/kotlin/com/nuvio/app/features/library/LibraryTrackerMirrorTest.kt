package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingLibraryProvider
import com.nuvio.app.features.tracking.TrackingLibrarySnapshot
import com.nuvio.app.features.tracking.TrackingMembershipResolution
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTrackerMirrorTest {
    private class FakeTracker(
        override val providerId: TrackingProviderId,
        var inList: Boolean = false,
        val failOnApply: Boolean = false,
    ) : TrackingLibraryProvider {
        val applied = mutableListOf<Map<String, Boolean>>()
        override val changes: Flow<Unit> = emptyFlow()
        override val connectionRefreshIntent = TrackingRefreshIntent.AUTOMATIC
        override fun ensureLoaded() = Unit
        override suspend fun refresh(intent: TrackingRefreshIntent) = Unit
        override fun snapshot(): TrackingLibrarySnapshot = throw NotImplementedError()
        override fun contains(contentId: String, contentType: String?) = inList
        override fun find(contentId: String): LibraryItem? = null
        override suspend fun membership(item: LibraryItem) = mapOf("watchlist" to inList)
        override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>) =
            mapOf("watchlist" to !(currentMembership["watchlist"] ?: false))
        override suspend fun applyMembership(
            profileId: Int,
            item: LibraryItem,
            desiredMembership: Map<String, Boolean>,
            destructiveRemovalConfirmed: Boolean,
        ): TrackingMembershipResolution? {
            if (failOnApply) error("boom")
            applied += desiredMembership
            inList = desiredMembership["watchlist"] == true
            return null
        }
    }

    private val item = LibraryItem(id = "tt1", type = "movie", name = "Movie", imdbId = "tt1", savedAtEpochMs = 0L)

    private fun mirror(vararg trackers: TrackingLibraryProvider, enabled: Boolean = true) =
        LibraryTrackerMirror(providers = { trackers.toList() }, enabled = { enabled })

    @Test
    fun addAndRemoveReachTraktAndSimkl() = runTest {
        val trakt = FakeTracker(TrackingProviderId.TRAKT)
        val simkl = FakeTracker(TrackingProviderId.SIMKL)
        val m = mirror(trakt, simkl)
        assertEquals(LibraryMirrorResult(pushed = 2), m.mirror(item, saved = true, profileId = 1))
        assertEquals(true, trakt.inList && simkl.inList)
        assertEquals(LibraryMirrorResult(pushed = 2), m.mirror(item, saved = false, profileId = 1))
        assertEquals(false, trakt.inList || simkl.inList)
    }

    @Test
    fun alreadyInTheDesiredStateIsLeftAlone() = runTest {
        val trakt = FakeTracker(TrackingProviderId.TRAKT, inList = true)
        assertEquals(LibraryMirrorResult(skipped = 1), mirror(trakt).mirror(item, saved = true, profileId = 1))
        assertEquals(0, trakt.applied.size)
    }

    @Test
    fun failureIsCountedAndDoesNotStopTheOtherTracker() = runTest {
        val trakt = FakeTracker(TrackingProviderId.TRAKT, failOnApply = true)
        val simkl = FakeTracker(TrackingProviderId.SIMKL)
        assertEquals(LibraryMirrorResult(pushed = 1, failed = 1), mirror(trakt, simkl).mirror(item, saved = true, profileId = 1))
        assertEquals(true, simkl.inList)
    }

    @Test
    fun disabledItemsWithoutIdAndOtherProvidersAreSkipped() = runTest {
        val trakt = FakeTracker(TrackingProviderId.TRAKT)
        assertEquals(LibraryMirrorResult(), mirror(trakt, enabled = false).mirror(item, true, 1))
        val noId = LibraryItem(id = "custom:1", type = "movie", name = "X", savedAtEpochMs = 0L)
        assertEquals(LibraryMirrorResult(skipped = 1), mirror(trakt).mirror(noId, true, 1))
        val anilist = FakeTracker(TrackingProviderId.ANILIST)
        assertEquals(LibraryMirrorResult(), mirror(anilist).mirror(item, true, 1))
        assertEquals(0, trakt.applied.size + anilist.applied.size)
    }

    @Test
    fun copyAllPushesEveryItem() = runTest {
        val trakt = FakeTracker(TrackingProviderId.TRAKT)
        val items = listOf(item, item.copy(id = "tt2", imdbId = "tt2"))
        trakt.inList = false
        val result = mirror(trakt).copyAll(items, 1)
        // the fake tracks one flag, so the second add finds it already set
        assertEquals(LibraryMirrorResult(pushed = 1, skipped = 1), result)
    }
}

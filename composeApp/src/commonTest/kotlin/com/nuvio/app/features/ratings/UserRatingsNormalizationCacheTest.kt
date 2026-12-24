package com.nuvio.app.features.ratings

import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingRatingTarget
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserRatingsNormalizationCacheTest {
    private val target = TrackingRatingTarget(
        scope = TrackingRatingScope.SHOW,
        kind = TrackingMediaKind.ANIME,
        ids = TrackingExternalIds(),
    )

    @Test
    fun `a rewritten target is reused for as long as the process runs`() {
        val cached = UserRatingsRepository.CachedNormalization(
            target = target.copy(scope = TrackingRatingScope.MOVIE),
            resolvedAtMs = 0L,
            changed = true,
        )
        assertTrue(isNormalizationReusable(cached, nowMs = 10 * 60_000L))
    }

    @Test
    fun `an untouched target is only reused briefly so a not-ready provider gets asked again`() {
        val cached = UserRatingsRepository.CachedNormalization(target = target, resolvedAtMs = 0L, changed = false)
        assertTrue(isNormalizationReusable(cached, nowMs = 30_000L))
        assertFalse(isNormalizationReusable(cached, nowMs = 61_000L))
    }
}

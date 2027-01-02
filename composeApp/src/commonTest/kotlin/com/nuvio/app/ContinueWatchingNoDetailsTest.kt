package com.nuvio.app

import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Hotfix 4.5.1 edge sweep: a Continue Watching card with no catalogue page never offers "details". */
class ContinueWatchingNoDetailsTest {
    private fun item(metaId: String, type: String = "movie") = ContinueWatchingItem(
        parentMetaId = metaId, parentMetaType = type, videoId = metaId, title = "T", subtitle = "", imageUrl = null,
        background = null, poster = null, seasonNumber = null, episodeNumber = null, episodeTitle = null,
        episodeThumbnail = null, released = null, isNextUp = false, resumePositionMs = 0L, durationMs = 0L,
        progressFraction = 0f,
    )

    @Test
    fun browserAndCloudCardsHaveNoDetailsPage() {
        assertTrue(item("browser:abc").hasNoDetailsPage())
        assertTrue(item("x", type = CloudLibraryContentType).hasNoDetailsPage())
    }

    @Test
    fun catalogueCardsKeepTheirDetailsPage() {
        assertFalse(item("tt1234567").hasNoDetailsPage())
    }
}

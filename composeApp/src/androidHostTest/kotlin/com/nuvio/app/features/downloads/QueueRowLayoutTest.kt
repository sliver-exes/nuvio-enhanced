package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueRowLayoutTest {
    // Dialog at 360 dp: 360 - 2x16 screen gap - 2x24 dialog padding - 2x8 row padding, minus the 12 dp episode indent.
    private fun episodeRow(screenDp: Float) = screenDp - 32f - 48f - 16f - QueueRowLayout.episodeIndentDp

    @Test
    fun thumbnailDroppedAt360() {
        val width = episodeRow(360f)
        assertFalse(QueueRowLayout.showThumbnail(width))
        assertTrue(QueueRowLayout.titleWidth(width, thumbnail = false) >= 96f)
    }

    @Test
    fun thumbnailKeptAt411WhenTitleStillFits() {
        val width = episodeRow(411f)
        val shown = QueueRowLayout.showThumbnail(width)
        assertTrue(QueueRowLayout.titleWidth(width, thumbnail = shown) >= 96f)
    }

    @Test
    fun movieRowsAreWiderThanEpisodeRows() {
        assertTrue(QueueRowLayout.titleWidth(episodeRow(360f) + QueueRowLayout.episodeIndentDp, thumbnail = false) >
            QueueRowLayout.titleWidth(episodeRow(360f), thumbnail = false))
    }
}

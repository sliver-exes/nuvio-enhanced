package com.nuvio.app.features.rclone

import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.watched.watchedItemKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneCloudActionsTest {
    private fun series(count: Int = 5): CloudCard {
        val hits = (1..count).map { RcloneLiveLogic.hitFor("r", "Show/Season ${if (it <= 3) 1 else 2}/Show.S0${if (it <= 3) 1 else 2}E0${if (it <= 3) it else it - 3}.mkv", 1) }
        return RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), RcloneBrowseState()).single()
    }

    private fun keys(card: CloudCard) = card.episodes.flatMap { watchedItemKeys("series", card.id, it.season, it.episode) }.toSet()

    @Test
    fun aSeriesMarkWritesOneItemPerEpisodeUnderTheCardId() {
        val card = series()
        val items = RcloneCloudActions.watchedItems(card)
        assertEquals(5, items.size)
        assertTrue(items.all { it.id == card.id && it.type == "series" })
        assertEquals("${card.id}:1:2", items.first { it.season == 1 && it.episode == 2 }.videoId)
    }

    @Test
    fun aMovieMarkIsOneItemWithTheFileVideoId() {
        val card = RcloneCloudLibrary.cardForFile(RcloneLiveLogic.hitFor("r", "Films/Alpha (2001).mkv", 1))
        val item = RcloneCloudActions.watchedItems(card).single()
        assertEquals("movie", item.type)
        assertEquals(card.id, item.id)
        assertEquals(RclonePaths.videoId("r", "Films/Alpha (2001).mkv"), item.videoId)
    }

    @Test
    fun aFolderHasNoWatchedState() {
        val folder = RcloneCloudLibrary.build(emptyList(), listOf("r" to "Docs"), listOf("r"), RcloneBrowseState()).single()
        assertTrue(RcloneCloudActions.watchedItems(folder).isEmpty())
        assertFalse(RcloneCloudActions.isWatched(folder, emptyList(), setOf("anything")))
    }

    @Test
    fun theSeriesBadgeNeedsEveryEpisode() {
        val card = series()
        val all = keys(card)
        assertTrue(RcloneCloudActions.isWatched(card, emptyList(), all))
        val missingOne = all - watchedItemKeys("series", card.id, 2, 2)
        assertFalse(RcloneCloudActions.isWatched(card, emptyList(), missingOne))
        assertFalse(RcloneCloudActions.isWatched(card, emptyList(), emptySet()))
    }

    @Test
    fun aSeriesIsWatchedWhenEveryFileIsMarkedUnderEitherFileId() {
        val card = series()
        val byFile = card.episodes.flatMap { e ->
            if (e.episode % 2 == 0) watchedItemKeys("movie", RcloneItemRef(e.remote, e.path).encode())
            else watchedItemKeys(CloudLibraryContentType, RclonePaths.videoId(e.remote, e.path))
        }.toSet()
        assertTrue(RcloneCloudActions.isWatched(card, emptyList(), byFile))
    }

    @Test
    fun aMovieIsWatchedByItsCardKeyOrItsFileKeys() {
        val card = RcloneCloudLibrary.cardForFile(RcloneLiveLogic.hitFor("r", "Films/Alpha (2001).mkv", 1))
        assertTrue(RcloneCloudActions.isWatched(card, emptyList(), watchedItemKeys("movie", card.id)))
        assertTrue(RcloneCloudActions.isWatched(card, emptyList(), watchedItemKeys(CloudLibraryContentType, RclonePaths.videoId("r", card.path))))
        assertFalse(RcloneCloudActions.isWatched(card, emptyList(), emptySet()))
    }

    @Test
    fun aMarkIsCappedAtAThousandEpisodesAndSaysSo() {
        val hits = (1..600).flatMap { n ->
            listOf(RcloneLiveLogic.hitFor("r", "Big/Season 1/Big.S01E${n.toString().padStart(3, '0')}.mkv", 1), RcloneLiveLogic.hitFor("r", "Big/Season 2/Big.S02E${n.toString().padStart(3, '0')}.mkv", 1))
        }
        val card = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), RcloneBrowseState()).single()
        assertTrue(card.episodesTruncated)
        assertEquals(RcloneCloudLibrary.EPISODE_CAP, card.episodes.size)
        assertEquals(RcloneCloudLibrary.EPISODE_CAP, RcloneCloudActions.watchedItems(card).size)
    }
}

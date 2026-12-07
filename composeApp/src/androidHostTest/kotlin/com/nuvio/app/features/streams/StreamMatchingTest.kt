package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.EpisodePlanStatus
import com.nuvio.app.features.downloads.PlannedEpisodeItem
import com.nuvio.app.features.downloads.buildSeasonLinks
import com.nuvio.app.features.downloads.matchSeasonEpisodes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamMatchingTest {
    private fun stream(
        addon: String,
        name: String,
        size: Long,
        file: String? = null,
    ) = StreamItem(
        name = name,
        url = "https://example.com/${name.hashCode()}-$size.mkv",
        addonName = addon,
        addonId = "addon:$addon:u",
        behaviorHints = StreamBehaviorHints(videoSize = size, filename = file),
    )

    private val gb = 1_000_000_000L
    private val reference = stream("A", "1080p", 2 * gb, "Show.S01E01.1080p.WEB-DL.x265-GRP.mkv")

    @Test
    fun otherAddonsAreNeverEquivalent() {
        val otherExact = stream("B", "1080p", 2 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        assertNull(StreamSourcePrefillSelector.selectMatching(reference, listOf(otherExact)))
    }

    @Test
    fun theResolutionMustBeTheSame() {
        val p720 = stream("A", "720p", 2 * gb, "Show.S01E02.720p.WEB-DL.x265-GRP.mkv")
        val p1080 = stream("A", "1080p", 5 * gb, "Show.S01E02.1080p.BluRay.x264-XYZ.mkv")
        assertEquals(p1080, StreamSourcePrefillSelector.selectMatching(reference, listOf(p720, p1080))?.stream)
        assertNull(StreamSourcePrefillSelector.selectMatching(reference, listOf(p720)))
    }

    @Test
    fun closestNameBeatsLargerSizeAtTheSameResolution() {
        val close = stream("A", "1080p", 2 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        val large = stream("A", "1080p", 8 * gb, "Show.S01E02.1080p.BluRay.x264-XYZ.mkv")
        assertEquals(close, StreamSourcePrefillSelector.selectMatching(reference, listOf(large, close))?.stream)
    }

    @Test
    fun noDownloadableStreamGivesNothing() {
        assertNull(StreamSourcePrefillSelector.selectMatching(reference, listOf(StreamItem(name = "x", addonName = "A", addonId = "a"))))
    }

    @Test
    fun seasonMatchingOnlyTouchesSelectedEpisodesAfterTheAnchor() {
        val e1 = MetaVideo(id = "s:1:1", title = "One", season = 1, episode = 1)
        val e2 = MetaVideo(id = "s:1:2", title = "Two", season = 1, episode = 2)
        val e3 = MetaVideo(id = "s:1:3", title = "Three", season = 1, episode = 3)
        val e4 = MetaVideo(id = "s:1:4", title = "Four", season = 1, episode = 4)
        val e5 = MetaVideo(id = "s:1:5", title = "Five", season = 1, episode = 5)
        val old1 = stream("B", "720p", gb, "Show.S01E01.720p.mkv")
        val p720 = stream("A", "720p", gb, "Show.S01E03.720p.mkv")
        val p1080 = stream("A", "1080p", 2 * gb, "Show.S01E03.1080p.WEB-DL.x265-GRP.mkv")
        val only480 = stream("A", "480p", gb, "Show.S01E04.480p.mkv")
        val items = listOf(
            PlannedEpisodeItem(e1, EpisodePlanStatus.Ready, streamCandidate = old1, allAvailableStreams = listOf(old1, reference)),
            PlannedEpisodeItem(e2, EpisodePlanStatus.Ready, streamCandidate = reference, allAvailableStreams = listOf(reference)),
            PlannedEpisodeItem(e3, EpisodePlanStatus.Ready, streamCandidate = p720, allAvailableStreams = listOf(p720, p1080)),
            PlannedEpisodeItem(e4, EpisodePlanStatus.Ready, streamCandidate = only480, allAvailableStreams = listOf(only480)),
            PlannedEpisodeItem(e5, EpisodePlanStatus.Ready, streamCandidate = p720, allAvailableStreams = listOf(p720, p1080)),
        )
        val out = matchSeasonEpisodes(items, e2, reference, torrentsSupported = false, isTarget = { it != e5 })
        assertEquals(old1, out[0].streamCandidate)
        assertEquals(reference, out[1].streamCandidate)
        assertEquals(p1080, out[2].streamCandidate)
        assertEquals(only480, out[3].streamCandidate)
        assertEquals(true, out[3].matchMissed)
        assertEquals(p720, out[4].streamCandidate)
    }

    @Test
    fun seasonLinksListCodesInOrderAndCountSkipped() {
        val links = buildSeasonLinks(listOf("S1E1" to "https://a/1", "S1E2" to null, "S1E3" to "https://a/3"))
        assertEquals("# S1E1\nhttps://a/1\n# S1E3\nhttps://a/3", links.text)
        assertEquals(2, links.copied)
        assertEquals(1, links.skipped)
    }
}

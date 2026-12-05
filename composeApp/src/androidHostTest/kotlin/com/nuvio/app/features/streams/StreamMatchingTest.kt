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
    fun sameAddonBeatsBetterOtherAddonMatch() {
        val otherExact = stream("B", "1080p", 2 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        val sameAddon720 = stream("A", "720p", gb, "Show.S01E02.720p.WEB-DL.x265-GRP.mkv")
        val pick = StreamSourcePrefillSelector.selectMatching(reference, listOf(otherExact, sameAddon720))
        assertEquals(sameAddon720.addonId, pick?.stream?.addonId)
    }

    @Test
    fun sameResolutionBeatsOthersWithinTheAddon() {
        val p720 = stream("A", "720p", 2 * gb, "Show.S01E02.720p.WEB-DL.x265-GRP.mkv")
        val p1080 = stream("A", "1080p", 5 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        assertEquals(p1080, StreamSourcePrefillSelector.selectMatching(reference, listOf(p720, p1080))?.stream)
    }

    @Test
    fun similarReleaseAndSizeBreakTies() {
        val otherGroup = stream("A", "1080p", 2 * gb, "Show.S01E02.1080p.BluRay.x264-XYZ.mkv")
        val sameGroup = stream("A", "1080p", 2 * gb + gb / 10, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        assertEquals(sameGroup, StreamSourcePrefillSelector.selectMatching(reference, listOf(otherGroup, sameGroup))?.stream)
        val near = stream("A", "1080p", 2 * gb + 1, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        val far = stream("A", "1080p", 8 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        assertEquals(near, StreamSourcePrefillSelector.selectMatching(reference, listOf(far, near))?.stream)
    }

    @Test
    fun fallsBackToClosestResolution() {
        val p720 = stream("A", "720p", gb, "Show.S01E02.720p.mkv")
        val p480 = stream("A", "480p", gb / 2, "Show.S01E02.480p.mkv")
        assertEquals(p720, StreamSourcePrefillSelector.selectMatching(reference, listOf(p480, p720))?.stream)
    }

    @Test
    fun noDownloadableStreamGivesNothing() {
        assertNull(StreamSourcePrefillSelector.selectMatching(reference, listOf(StreamItem(name = "x", addonName = "A", addonId = "a"))))
    }

    @Test
    fun seasonMatchingRepicksOthersAndKeepsTheAnchor() {
        val e1 = MetaVideo(id = "s:1:1", title = "One", season = 1, episode = 1)
        val e2 = MetaVideo(id = "s:1:2", title = "Two", season = 1, episode = 2)
        val e3 = MetaVideo(id = "s:1:3", title = "Three", season = 1, episode = 3)
        val p720 = stream("A", "720p", gb, "Show.S01E02.720p.mkv")
        val p1080 = stream("A", "1080p", 2 * gb, "Show.S01E02.1080p.WEB-DL.x265-GRP.mkv")
        val items = listOf(
            PlannedEpisodeItem(e1, EpisodePlanStatus.Ready, streamCandidate = reference, allAvailableStreams = listOf(reference)),
            PlannedEpisodeItem(e2, EpisodePlanStatus.Ready, streamCandidate = p720, allAvailableStreams = listOf(p720, p1080)),
            PlannedEpisodeItem(e3, EpisodePlanStatus.NoSourceFound),
        )
        val out = matchSeasonEpisodes(items, e1, reference, torrentsSupported = false)
        assertEquals(reference, out[0].streamCandidate)
        assertEquals(p1080, out[1].streamCandidate)
        assertNull(out[2].streamCandidate)
    }

    @Test
    fun seasonLinksListCodesInOrderAndCountSkipped() {
        val links = buildSeasonLinks(listOf("S1E1" to "https://a/1", "S1E2" to null, "S1E3" to "https://a/3"))
        assertEquals("# S1E1\nhttps://a/1\n# S1E3\nhttps://a/3", links.text)
        assertEquals(2, links.copied)
        assertEquals(1, links.skipped)
    }
}

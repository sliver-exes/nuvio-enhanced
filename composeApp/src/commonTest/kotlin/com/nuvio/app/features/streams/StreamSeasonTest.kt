package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamSeasonTest {

    private fun stream(
        title: String? = null,
        name: String? = null,
        filename: String? = null,
        parsedSeasons: List<Int> = emptyList(),
    ) = StreamItem(
        name = name,
        title = title,
        addonName = "AniScraper",
        addonId = "aniscraper",
        behaviorHints = StreamBehaviorHints(filename = filename),
        clientResolve = parsedSeasons.takeIf { it.isNotEmpty() }?.let {
            StreamClientResolve(stream = StreamClientResolveStream(raw = StreamClientResolveRaw(parsed = StreamClientResolveParsed(seasons = it))))
        },
    )

    @Test
    fun `reads the season from SxxEyy, Season N and S3`() {
        assertEquals(setOf(3), StreamSeason.seasonsIn("[Group] High School DxD S03E01 1080p"))
        assertEquals(setOf(3), StreamSeason.seasonsIn("High School DxD Season 3 Episode 1"))
        assertEquals(setOf(3), StreamSeason.seasonsIn("High School DxD S3 BD"))
        assertEquals(setOf(2), StreamSeason.seasonsIn("show.s02.e05.mkv"))
        assertEquals(setOf(2), StreamSeason.seasonsIn("2nd Season - 05"))
    }

    @Test
    fun `a pack range covers every season in it`() {
        assertEquals(setOf(1, 2, 3), StreamSeason.seasonsIn("Show S01-S03 Complete"))
        assertEquals(setOf(1, 2, 3), StreamSeason.seasonsIn("Show Seasons 1-3"))
    }

    @Test
    fun `absolute numbering and resolutions name no season`() {
        assertEquals(emptySet(), StreamSeason.seasonsIn("[Group] High School DxD - 01 [1080p x265 10bit]"))
        assertEquals(emptySet(), StreamSeason.seasonsIn("Movie 2019 1920x1080 DDP5.1 H264-GRP"))
        assertEquals(emptySet(), StreamSeason.seasonsIn(""))
    }

    @Test
    fun `another season than the requested one is set aside`() {
        val s3 = stream(title = "High School DxD S03E01", name = "Season 3 Episode 1")
        val s2 = stream(filename = "High.School.DxD.S02E01.mkv")
        assertTrue(StreamSeason.isOtherSeason(s3, 1))
        assertTrue(StreamSeason.isOtherSeason(s2, 1))
        assertFalse(StreamSeason.isOtherSeason(s3, 3))
    }

    @Test
    fun `a matching or unnumbered stream stays`() {
        assertFalse(StreamSeason.isOtherSeason(stream(title = "DxD S01E01 1080p"), 1))
        assertFalse(StreamSeason.isOtherSeason(stream(title = "DxD - 01 [BD]"), 1))
        assertFalse(StreamSeason.isOtherSeason(stream(title = "DxD S01-S03 pack"), 2))
    }

    @Test
    fun `a movie request hides nothing`() {
        assertFalse(StreamSeason.isOtherSeason(stream(title = "Film S03E01 leftovers"), null))
    }

    @Test
    fun `parsed seasons count as well`() {
        assertTrue(StreamSeason.isOtherSeason(stream(title = "DxD 01", parsedSeasons = listOf(3)), 1))
    }

    @Test
    fun `marking a group sets the flag only on other seasons`() {
        val group = AddonStreamGroup(
            addonName = "AniScraper",
            addonId = "aniscraper",
            streams = listOf(stream(title = "S03E01"), stream(title = "S01E01"), stream(title = "01")),
        )
        val marked = StreamSeason.mark(group, 1)
        assertEquals(listOf(true, false, false), marked.streams.map { it.otherSeason })
        assertTrue(StreamSeason.mark(group, null) === group)
    }

    @Test
    fun `the list hides other seasons until asked and still counts them`() {
        val group = StreamSeason.mark(
            AddonStreamGroup(
                addonName = "AniScraper",
                addonId = "aniscraper",
                streams = listOf(stream(title = "S03E01"), stream(title = "S02E01"), stream(title = "S01E01")),
            ),
            1,
        )
        val hidden = StreamsUiState(groups = listOf(group))
        assertEquals(1, hidden.filteredGroups.single().streams.size)
        assertEquals(2, hidden.otherSeasonCount)
        assertEquals(1, hidden.inSeasonStreams.size)

        val shown = hidden.copy(showOtherSeasons = true)
        assertEquals(3, shown.filteredGroups.single().streams.size)
        assertEquals(2, shown.otherSeasonCount)
        assertEquals(1, shown.inSeasonStreams.size)
    }

    @Test
    fun `season download choice leaves other seasons out`() {
        val streams = listOf(stream(title = "S03E01"), stream(title = "S01E01"), stream(title = "01"))
        assertEquals(2, StreamSeason.inSeason(streams, 1).size)
        assertEquals(3, StreamSeason.inSeason(streams, null).size)
    }

    @Test
    fun `a special is another season for a regular episode`() {
        val special = stream(filename = "[Judas] High School DxD S1 - SP02.mkv")
        assertTrue(StreamSeason.isOtherSeason(special, 1))
        assertFalse(StreamSeason.isOtherSeason(stream(filename = "High School DxD - SP02.mkv"), 0))
        assertFalse(StreamSeason.isOtherSeason(special, null))
        assertTrue(StreamSeason.isOtherSeason(stream(title = "Show S1 OVA 1080p"), 1))
        assertFalse(StreamSeason.isOtherSeason(stream(title = "Show S1 Complete + OVA + Specials"), 1))
        assertFalse(StreamSeason.isOtherSeason(stream(filename = "[Judas] High School DxD S1 - 05.mkv"), 1))
    }
}

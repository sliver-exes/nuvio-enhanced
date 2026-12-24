package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.AniSkipResponse
import com.nuvio.app.features.player.skip.ArmEntry
import com.nuvio.app.features.player.skip.IntroDbSegmentsResponse
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.SkipLabelKind
import com.nuvio.app.features.player.skip.imdbSeasonOf
import com.nuvio.app.features.player.skip.skipLabelKind
import com.nuvio.app.features.player.skip.toSkipIntervals
import com.nuvio.app.features.player.skip.withoutRecapOnFirstEpisode
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fixtures are the real API responses for High School DxD S1E1 (MAL 11617, tt2230051), fetched 2026-12-05. */
class SkipLabelTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val aniSkipDxd = """{"found":true,"results":[{"interval":{"startTime":893.661,"endTime":983.661},"skipType":"op","skipId":"539a7cc7-cca0-4f67-a193-a5755f3000ff","episodeLength":1425},{"interval":{"startTime":1327.254,"endTime":1417.254},"skipType":"ed","skipId":"81ef5b6f-11e2-4dcb-afb5-5d999c614b96","episodeLength":1432.973},{"interval":{"startTime":2.612,"endTime":92.612},"skipType":"mixed-op","skipId":"447aef24-6835-409c-9fc3-9072c12f1fb1","episodeLength":1453.494}],"message":"Successfully found skip times","statusCode":200}"""
    private val introDbDxd = """{"imdb_id":"tt2230051","media_type":"tv","is_movie":false,"season":1,"episode":1,"intro":{"start_sec":893.661,"end_sec":983.661,"start_ms":893661,"end_ms":983661,"confidence":1,"submission_count":1,"updated_at":"2026-07-11T09:09:01.427Z"},"recap":null,"outro":{"start_sec":1316.815,"end_sec":1406.905,"start_ms":1316815,"end_ms":1406905,"confidence":1,"submission_count":1,"updated_at":"2026-07-08T04:26:30.375Z"},"post_credits":null,"no_intro":false,"no_recap":false,"no_outro":false}"""
    private val introDbBreakingBad = """{"imdb_id":"tt0903747","media_type":"tv","is_movie":false,"season":1,"episode":2,"intro":{"start_sec":314.5,"end_sec":331,"start_ms":314500,"end_ms":331000,"confidence":1,"submission_count":5,"updated_at":"2026-08-23T05:11:33.337Z"},"recap":null,"outro":{"start_sec":2843,"end_sec":2901,"start_ms":2843000,"end_ms":2901000,"confidence":1,"submission_count":1,"updated_at":"2026-04-14T12:21:31.428Z"},"post_credits":null,"no_intro":false,"no_recap":false,"no_outro":false}"""
    private val armDxd = """[{"myanimelist":11617,"thetvdb-season":1},{"myanimelist":12729,"thetvdb-season":0},{"myanimelist":15451,"thetvdb-season":2},{"myanimelist":24703,"thetvdb-season":3},{"myanimelist":30300,"thetvdb-season":0},{"myanimelist":32215,"thetvdb-season":0},{"myanimelist":34281,"thetvdb-season":4}]"""

    private val aniSkip get() = json.decodeFromString<AniSkipResponse>(aniSkipDxd).toSkipIntervals()
    private val introDb get() = json.decodeFromString<IntroDbSegmentsResponse>(introDbDxd).toSkipIntervals()

    @Test
    fun aniSkipOpeningAndEndingBecomeIntroAndCredits() {
        val labels = aniSkip.associate { it.type to skipLabelKind(it.type) }
        assertEquals(SkipLabelKind.INTRO, labels["op"])
        assertEquals(SkipLabelKind.INTRO, labels["mixed-op"])
        assertEquals(SkipLabelKind.CREDITS, labels["ed"])
        assertTrue(aniSkip.none { skipLabelKind(it.type) == SkipLabelKind.RECAP })
    }

    @Test
    fun aniSkipKeepsOnlyTheCutMatchingThePlayingFile() {
        val response = json.decodeFromString<AniSkipResponse>(aniSkipDxd)
        assertEquals(listOf("op", "ed"), response.toSkipIntervals(durationSec = 1425).map { it.type })
        assertEquals(listOf("mixed-op"), response.toSkipIntervals(durationSec = 1453).map { it.type })
        assertTrue(response.toSkipIntervals(durationSec = 1000).isEmpty())
    }

    @Test
    fun introDbSegmentsAreLabelledBySegmentType() {
        assertEquals(listOf(SkipLabelKind.INTRO, SkipLabelKind.CREDITS), introDb.map { skipLabelKind(it.type) })
        val normal = json.decodeFromString<IntroDbSegmentsResponse>(introDbBreakingBad).toSkipIntervals()
        assertEquals(listOf(SkipLabelKind.INTRO, SkipLabelKind.CREDITS), normal.map { skipLabelKind(it.type) })
    }

    @Test
    fun recapAndMixedTypesMapToTheirOwnLabel() {
        assertEquals(SkipLabelKind.RECAP, skipLabelKind("recap"))
        assertEquals(SkipLabelKind.CREDITS, skipLabelKind("mixed-ed"))
        assertEquals(SkipLabelKind.INTRO, skipLabelKind("OP"))
    }

    @Test
    fun firstEpisodeNeverKeepsARecap() {
        val withRecap = aniSkip + introDb + SkipInterval(0.0, 60.0, "recap", "animeskip")
        val cleaned = withRecap.withoutRecapOnFirstEpisode(season = 1, episode = 1)
        assertTrue(cleaned.none { skipLabelKind(it.type) == SkipLabelKind.RECAP })
        assertEquals(withRecap.size - 1, cleaned.size)
        assertEquals(withRecap, withRecap.withoutRecapOnFirstEpisode(season = 1, episode = 2))
        assertEquals(withRecap, withRecap.withoutRecapOnFirstEpisode(season = 2, episode = 1))
    }

    @Test
    fun chapterRecapOnFirstEpisodeIsDroppedAfterMerge() {
        val chapters = listOf(SkipInterval(0.0, 45.0, "recap", "chapters"))
        val merged = mergeSkipIntervals(introDb, chapters).withoutRecapOnFirstEpisode(1, 1)
        assertEquals(listOf("intro", "outro"), merged.map { it.type })
    }

    @Test
    fun armSeasonSkipsOvaEntriesBetweenSeasons() {
        val entries = json.decodeFromString<List<ArmEntry>>(armDxd)
        assertEquals(1, entries.imdbSeasonOf(11617))
        // The entry sits at index 2, but an OVA sits at index 1, so it is season 2, not 3.
        assertEquals(2, entries.imdbSeasonOf(15451))
        assertEquals(3, entries.imdbSeasonOf(24703))
    }

    @Test
    fun armSeasonIsUnknownWhenEntryIsMissing() {
        val entries = json.decodeFromString<List<ArmEntry>>(armDxd)
        assertNull(entries.imdbSeasonOf(999999))
        assertNull(entries.imdbSeasonOf(null))
    }
}

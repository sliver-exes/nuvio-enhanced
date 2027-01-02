package com.nuvio.app.features.downloads

import com.nuvio.app.features.rclone.ArtOnlineTestHooks
import com.nuvio.app.features.rclone.RcloneArt
import com.nuvio.app.features.rclone.RcloneArtOnline
import com.nuvio.app.features.rclone.RcloneNameParser
import com.nuvio.app.features.rclone.RcloneTextStore
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Issue 450 item 26: a poster from the file name, for every download, never a wrong one. */
class ForkNameArtworkTest {
    private class MemStore : RcloneTextStore {
        val files = HashMap<String, String>()
        override fun read(path: String): String? = files[path]
        override fun write(path: String, text: String) { files[path] = text }
    }

    private val asked = ArrayList<String>()

    /** TMDB answers [json] for every search; [asked] keeps the decoded request URLs. */
    private fun tmdb(json: String) {
        RcloneArt.testStore = MemStore()
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url -> asked += url.replace("%20", " ").replace("+", " "); json },
            post = { _, _ -> error("no AniList here") },
            tmdbKey = "k",
            imdbFor = { "tt0000001" },
        )
    }

    private fun movie(id: Int, title: String, year: Int) =
        """{"id":$id,"media_type":"movie","title":"$title","release_date":"$year-01-01","poster_path":"/m$id.jpg"}"""

    private fun tv(id: Int, name: String, year: Int) =
        """{"id":$id,"media_type":"tv","name":"$name","first_air_date":"$year-01-01","poster_path":"/t$id.jpg"}"""

    private fun results(vararg hits: String) = """{"results":[${hits.joinToString(",")}]}"""

    @BeforeTest
    fun setUp() {
        asked.clear()
    }

    @AfterTest
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArt.testStore = null
    }

    // ---- parsing: real-world names ------------------------------------------------------------------------------

    @Test
    fun releaseNamesParseToTitleAndYear() {
        val kill = RcloneNameParser.parse("Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.HEVC-xxx.mkv")
        assertEquals("Kill Boksoon", kill.title)
        assertEquals(2023, kill.year)
        val underscores = RcloneNameParser.parse("The_Matrix_1999_1080p_BluRay_x264.mkv")
        assertEquals("The Matrix", underscores.title)
        assertEquals(1999, underscores.year)
        val brackets = RcloneNameParser.parse("Dune (2021) [2160p] [HDR].mkv")
        assertEquals("Dune", brackets.title)
        assertEquals(2021, brackets.year)
    }

    @Test
    fun seriesNamesParseToShowAndEpisode() {
        val show = RcloneNameParser.parse("Show.Name.S02E05.1080p.WEB.x264.mkv")
        assertEquals("Show Name", show.title)
        assertEquals(2, show.season)
        assertEquals(5, show.episode)
        val anime = RcloneNameParser.parse("[SubsPlease] Frieren - 05 (1080p) [ABCD1234].mkv")
        assertEquals("Frieren", anime.title)
        assertEquals(5, anime.episode)
    }

    @Test
    fun onlyNamesThatLookLikeAReleaseAreSearched() {
        listOf(
            "Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.HEVC-xxx.mkv",
            "Show.Name.S02E05.1080p.WEB.x264.mkv",
            "The_Matrix_1999_1080p_BluRay_x264.mkv",
            "Dune (2021) [2160p] [HDR].mkv",
            "[SubsPlease] Frieren - 05 (1080p) [ABCD1234].mkv",
            "Some.Movie.1080p.BluRay.mkv",
        ).forEach { assertTrue(ForkNameArtwork.isSearchable(it), "searchable: $it") }
        listOf("IMG_0042.mp4", "Holiday video.mp4", "Recording 1.mp4", "Study Notes Lecture 04.mp4", "1080p.mkv", "download", "a.zip")
            .forEach { assertFalse(ForkNameArtwork.isSearchable(it), "left to the frame: $it") }
    }

    // ---- match selection ----------------------------------------------------------------------------------------

    @Test
    fun theTitleAndYearPickTheRightPoster() = runTest {
        tmdb(results(movie(1, "Kill Boksoon", 2023), movie(2, "Kill Bill: Vol. 1", 2003)))
        val poster = ForkNameArtwork.posterFor("Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.HEVC-xxx.mkv")
        assertTrue(assertNotNull(poster).endsWith("/m1.jpg"), "poster: $poster")
        assertTrue(asked.single().contains("query=Kill Boksoon"), "searched by the parsed title: ${asked.single()}")
    }

    @Test
    fun theYearPicksTheRightRemake() = runTest {
        tmdb(results(movie(10, "Dune", 1984), movie(11, "Dune", 2021)))
        val poster = ForkNameArtwork.posterFor("Dune (2021) [2160p] [HDR].mkv")
        assertTrue(assertNotNull(poster).endsWith("/m11.jpg"), "poster: $poster")
    }

    @Test
    fun anEpisodeNameGetsTheShowNotAFilmOfTheSameName() = runTest {
        tmdb(results(movie(20, "Show Name", 2010), tv(21, "Show Name", 2015)))
        val poster = ForkNameArtwork.posterFor("Show.Name.S02E05.1080p.WEB.x264.mkv")
        assertTrue(assertNotNull(poster).endsWith("/t21.jpg"), "poster: $poster")
    }

    @Test
    fun aWeakMatchGivesNoPosterSoTheFrameStays() = runTest {
        // Different title: nothing close enough.
        tmdb(results(movie(30, "Killing Me Softly", 2023)))
        assertNull(ForkNameArtwork.posterFor("Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.HEVC-xxx.mkv"))
        // Same title, a different year (an older film): not accepted.
        tmdb(results(movie(31, "Dune", 1984)))
        assertNull(ForkNameArtwork.posterFor("Dune.2021.1080p.BluRay.x264.mkv"))
        // Tags only and a longer title: a tags-only name needs an almost exact title.
        tmdb(results(movie(32, "Some Movies", 2012)))
        assertNull(ForkNameArtwork.posterFor("Some.Movie.1080p.BluRay.mkv"))
    }

    @Test
    fun twoEqualTitlesWithoutAYearAreAmbiguousAndGiveNoPoster() = runTest {
        tmdb(results(movie(40, "Dune", 1984), movie(41, "Dune", 2021)))
        assertNull(ForkNameArtwork.posterFor("Dune.1080p.BluRay.mkv"))
    }

    @Test
    fun aNameThatIsNoTitleIsNeverSearched() = runTest {
        tmdb(results(movie(50, "Recording", 2007)))
        assertNull(ForkNameArtwork.posterFor("Recording 1.mp4"))
        assertNull(ForkNameArtwork.posterFor("IMG_0042.mp4"))
        assertTrue(asked.isEmpty(), "no request for a plain name: $asked")
    }

    // ---- which records, and the backfill loop ------------------------------------------------------------------

    private fun record(
        id: String,
        metaId: String = "browser:$id",
        name: String = "Kill.Boksoon.2023.2160p.zip",
        poster: String? = null,
    ) = DownloadItem(
        id = id, contentType = "movie", parentMetaId = metaId, parentMetaType = "movie", videoId = metaId, title = name.substringBeforeLast('.'),
        streamTitle = name, providerName = "Browser", sourceUrl = "https://e.com/$id", fileName = "$id.mkv",
        status = DownloadStatus.Completed, poster = poster, createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    @Test
    fun onlyLinkAndCloudRecordsWithoutArtworkNeedAName() {
        assertTrue(ForkNameArtwork.needsName(record("a")))
        assertTrue(ForkNameArtwork.needsName(record("b", metaId = "rclone:remote:path/x.mkv")))
        assertFalse(ForkNameArtwork.needsName(record("c", poster = "https://img/p.jpg")), "has a poster")
        assertFalse(ForkNameArtwork.needsName(record("d", metaId = "tt0133093")), "a catalogue title keeps the id-based backfill")
    }

    @Test
    fun theBackfillGivesAnOldRecordItsPosterAndAsksOncePerName() = runTest {
        val asked = ArrayList<String>()
        val applied = ArrayList<Pair<String, ResolvedArtwork>>()
        val lookup: suspend (String) -> String? = { name -> asked += name; if (name.startsWith("Kill.Boksoon")) "https://img/kb.jpg" else null }
        val items = listOf(
            record("a"),
            record("b"), // the same release downloaded twice: one lookup
            record("c", name = "Holiday video.mp4"),
            record("d", poster = "https://img/has.jpg"),
        )
        val tried = HashSet<String>()
        ForkNameArtwork.resolve(items, lookup, { id, art -> applied += id to art }, tried)
        assertEquals(listOf("a", "b"), applied.map { it.first })
        assertEquals("https://img/kb.jpg", applied.first().second.poster)
        assertEquals(2, asked.size, "Kill.Boksoon once, Holiday once: $asked")
        ForkNameArtwork.resolve(items, lookup, { id, art -> applied += id to art }, tried)
        assertEquals(2, asked.size, "a second pass asks nothing again")
    }

    @Test
    fun aLookupThatCannotReachTheNetworkIsTriedAgainLater() = runTest {
        var online = false
        val lookup: suspend (String) -> String? = { if (online) "https://img/kb.jpg" else error("offline") }
        val applied = ArrayList<String>()
        val tried = HashSet<String>()
        val items = listOf(record("a"))
        ForkNameArtwork.resolve(items, lookup, { id, _ -> applied += id }, tried)
        assertTrue(applied.isEmpty())
        online = true
        ForkNameArtwork.resolve(items, lookup, { id, _ -> applied += id }, tried)
        assertEquals(listOf("a"), applied)
    }
}

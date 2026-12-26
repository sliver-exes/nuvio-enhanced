package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class ArtMemoryStore : RcloneTextStore {
    val files = HashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

private fun candidate(
    id: String,
    title: String,
    year: Int?,
    media: ArtMedia = ArtMedia.Movie,
    poster: String? = "https://image.example/$id.jpg",
    alt: List<String> = emptyList(),
) = ArtCandidate("tmdb", id, media, title, alt, year, poster)

private fun query(title: String, year: Int? = null, season: Int? = null, episode: Int? = null, anime: Boolean = false) =
    ArtQuery(title, year, season, episode, anime)

class RcloneMatcherTest {
    @Test
    fun anExactTitleAndYearIsAccepted() {
        val best = RcloneMatcher.best(
            query("The Matrix", 1999),
            listOf(candidate("2", "The Matrix Reloaded", 2003), candidate("1", "The Matrix", 1999)),
        )
        assertEquals("1", assertNotNull(best).candidate.id)
        assertTrue(best.confidence >= RcloneMatcher.ACCEPT)
    }

    @Test
    fun aYearOffByOneStillMatchesButFarOffDoesNot() {
        assertNotNull(RcloneMatcher.best(query("The Matrix", 2000), listOf(candidate("1", "The Matrix", 1999))))
        assertNull(RcloneMatcher.best(query("Dune", 1984), listOf(candidate("1", "Dune", 2021))))
    }

    @Test
    fun aSimilarButLongerTitleIsRejected() {
        assertNull(RcloneMatcher.best(query("The Matrix", 1999), listOf(candidate("2", "The Matrix Reloaded", 2003))))
    }

    @Test
    fun tagsOnlyNamesNeedAnAlmostExactTitle() {
        assertNull(RcloneMatcher.best(query("Some Film"), listOf(candidate("1", "Some Film Returns", 2010))))
        assertNotNull(RcloneMatcher.best(query("Some Film"), listOf(candidate("1", "Some Film", 2010))))
    }

    @Test
    fun withoutAYearTwoEqualTitlesAreAmbiguousAndLeftUnmatched() {
        val both = listOf(candidate("1", "Dune", 1984), candidate("2", "Dune", 2021))
        assertNull(RcloneMatcher.best(query("Dune"), both))
        assertNotNull(RcloneMatcher.best(query("Dune", 2021), both))
    }

    @Test
    fun anEpisodeNeverMatchesAFilm() {
        val best = RcloneMatcher.best(
            query("Dune", season = 1, episode = 2),
            listOf(candidate("1", "Dune", 1984), candidate("2", "Dune", 2021, ArtMedia.Tv)),
        )
        assertEquals("2", assertNotNull(best).candidate.id)
        assertNull(RcloneMatcher.best(query("Dune", season = 1, episode = 2), listOf(candidate("1", "Dune", 1984))))
    }

    @Test
    fun aResultWithoutAPosterIsNotUsed() {
        assertNull(RcloneMatcher.best(query("Heat", 1995), listOf(candidate("1", "Heat", 1995, poster = null))))
    }

    @Test
    fun anOriginalTitleCanMatch() {
        val best = RcloneMatcher.best(
            query("Sen to Chihiro no Kamikakushi", 2001),
            listOf(candidate("1", "Spirited Away", 2001, alt = listOf("Sen to Chihiro no Kamikakushi"))),
        )
        assertNotNull(best)
    }

    @Test
    fun similarityIsCaseAndPunctuationBlind() {
        assertEquals(1.0, RcloneMatcher.similarity("The Office", "the.office"))
        assertEquals(0.0, RcloneMatcher.similarity("abc", "xyz"))
    }

    @Test
    fun onlyTitleLikeNamesGetALookup() {
        fun like(name: String): Boolean {
            val parsed = RcloneNameParser.parse(name)
            return RcloneMatcher.isTitleLike(parsed, RcloneLookupNames.query("Folder/$name", parsed))
        }
        assertTrue(like("Heat.1995.1080p.BluRay.mkv"))
        assertTrue(like("Show.Name.S02E05.mkv"))
        assertTrue(like("Some Film 1080p WEB-DL.mkv"))
        assertFalse(like("lecture 3.mp4"))
        assertFalse(like("IMG_0042.mp4"))
        assertFalse(like("Family holiday.mp4"))
    }
}

class RcloneLookupNamesTest {
    @Test
    fun anEpisodeNamedOnlyByItsNumberTakesTheSeriesFolder() {
        val path = "Shows/Breaking Bad (2008)/Season 1/S01E02.mkv"
        val q = RcloneLookupNames.query(path, RcloneNameParser.parse("S01E02.mkv"))
        assertEquals("Breaking Bad", q.title)
        assertEquals(2008, q.year)
        assertEquals(1, q.season)
        assertEquals(2, q.episode)
        assertEquals("Shows/Breaking Bad (2008)", RcloneLookupNames.seriesFolderPath(path))
    }

    @Test
    fun aTitleInTheFileNameWinsOverTheFolder() {
        val path = "Shows/Misc/Show.Name.S02E05.720p.mkv"
        val q = RcloneLookupNames.query(path, RcloneNameParser.parse("Show.Name.S02E05.720p.mkv"))
        assertEquals("Show Name", q.title)
    }

    @Test
    fun aMovieKeepsItsOwnTitleAndYear() {
        val q = RcloneLookupNames.query("Movies/Heat.1995.1080p.mkv", RcloneNameParser.parse("Heat.1995.1080p.mkv"))
        assertEquals("Heat", q.title)
        assertEquals(1995, q.year)
        assertFalse(q.isEpisode)
    }

    @Test
    fun aFansubNameLooksLikeAnime() {
        val q = RcloneLookupNames.query("Anime/x.mkv", RcloneNameParser.parse("[SubGroup] Show Name - 05 [1080p].mkv"))
        assertEquals("Show Name", q.title)
        assertEquals(5, q.episode)
        assertTrue(q.anime)
    }

    @Test
    fun theKeyIsTheSameForEveryEpisodeOfASeries() {
        val a = query("Show Name", 2019, 1, 1)
        val b = query("show.name", 2019, 1, 9)
        assertEquals(a.key, b.key)
        assertTrue(a.key != query("Show Name", 2019).key)
    }

    @Test
    fun aFolderWithoutASeriesNameHasNoSeriesPath() {
        assertNull(RcloneLookupNames.seriesFolder("Season 1/S01E01.mkv"))
        assertNull(RcloneLookupNames.seriesFolderPath("S01E01.mkv"))
    }
}

class RcloneSidecarsTest {
    @Test
    fun aVideosOwnPosterBeatsTheFolderPoster() {
        val images = listOf("Movie-poster.jpg", "poster.jpg", "folder.jpg")
        assertEquals("Movie-poster.jpg", RcloneSidecars.imageFor("Movie.mkv", images))
        assertEquals("poster.jpg", RcloneSidecars.imageFor("Other.mkv", images))
        assertEquals("folder.png", RcloneSidecars.imageFor("A.mkv", listOf("cover.jpg", "folder.png")))
        assertNull(RcloneSidecars.imageFor("A.mkv", emptyList()))
    }

    @Test
    fun onlyPossibleArtIsKeptFromAListing() {
        val bases = setOf("movie")
        assertTrue(RcloneSidecars.isArtName("poster.JPG", bases))
        assertTrue(RcloneSidecars.isArtName("Movie-thumb.jpg", bases))
        assertTrue(RcloneSidecars.isArtName("Movie.png", bases))
        assertFalse(RcloneSidecars.isArtName("IMG_0001.jpg", bases))
        assertFalse(RcloneSidecars.isArtName("Other-poster.jpg", bases))
    }

    @Test
    fun theListingKeepsSidecarsButNotEveryPicture() {
        val json = """{"list":[
            {"Name":"Movie.mkv","Size":10,"IsDir":false},
            {"Name":"Movie-poster.jpg","Size":5,"IsDir":false},
            {"Name":"IMG_1.jpg","Size":1,"IsDir":false},
            {"Name":"Movie.nfo","Size":1,"IsDir":false},
            {"Name":"notes.nfo","Size":1,"IsDir":false},
            {"Name":"poster.jpg","Size":1,"IsDir":false}]}"""
        val folder = RcloneListing.parse(json)
        assertEquals(listOf("Movie-poster.jpg", "poster.jpg"), folder.images)
        assertEquals(listOf("Movie.nfo"), folder.nfos)
        assertEquals(1, folder.videos.size)
    }

    @Test
    fun theInfoFileIsTheVideosOwnThenTheFolders() {
        assertEquals("Film.nfo", RcloneSidecars.infoFor("Film.mkv", listOf("Film.nfo", "tvshow.nfo")))
        assertEquals("tvshow.nfo", RcloneSidecars.infoFor("Other.mkv", listOf("tvshow.nfo")))
        assertEquals("tvshow.nfo", RcloneSidecars.seriesInfo(listOf("movie.nfo", "tvshow.nfo")))
        assertNull(RcloneSidecars.infoFor("Other.mkv", listOf("Film.nfo")))
    }
}

class RcloneNfoTest {
    @Test
    fun aMovieNfoGivesTitleYearIdsAndPoster() {
        val nfo = assertNotNull(
            RcloneNfoParser.parse(
                """<?xml version="1.0"?><movie><title>Heat &amp; Dust</title><year>1995</year>
                <uniqueid type="imdb" default="true">tt0113277</uniqueid><uniqueid type="tmdb">949</uniqueid>
                <thumb aspect="poster">https://image.example/p.jpg</thumb></movie>""",
            ),
        )
        assertEquals("movie", nfo.kind)
        assertEquals("Heat & Dust", nfo.title)
        assertEquals(1995, nfo.year)
        assertEquals("tt0113277", nfo.imdbId)
        assertEquals("949", nfo.tmdbId)
        assertEquals("https://image.example/p.jpg", nfo.posterUrl)
    }

    @Test
    fun anEpisodeNfoIsRecognisedAsOne() {
        val nfo = assertNotNull(RcloneNfoParser.parse("<episodedetails><title>Pilot</title><aired>2008-01-20</aired></episodedetails>"))
        assertEquals("episodedetails", nfo.kind)
        assertEquals(2008, nfo.year)
    }

    @Test
    fun cdataAndLegacyTagsWork() {
        val nfo = assertNotNull(RcloneNfoParser.parse("<tvshow><title><![CDATA[A & B]]></title><tmdbid>12</tmdbid><imdbid>tt100</imdbid></tvshow>"))
        assertEquals("A & B", nfo.title)
        assertEquals("12", nfo.tmdbId)
        assertEquals("tt100", nfo.imdbId)
    }

    @Test
    fun somethingThatIsNotAnNfoIsNull() {
        assertNull(RcloneNfoParser.parse("hello"))
    }
}

class RcloneMatchIdTest {
    @Test
    fun theIdRoundTripsForTmdbAndAniList() {
        val film = RcloneMatchId.encode(candidate("603", "The Matrix", 1999), "tt0133093")
        assertEquals("tmdb:movie:603|imdb:tt0133093", film)
        assertEquals(mapOf("tmdb" to "movie:603", "imdb" to "tt0133093"), RcloneMatchId.parse(film))

        val show = RcloneMatchId.encode(candidate("1396", "Breaking Bad", 2008, ArtMedia.Tv), null)
        assertEquals("tmdb:tv:1396", show)

        val anime = ArtCandidate("anilist", "21", ArtMedia.Anime, "One Piece", emptyList(), 1999, "x")
        assertEquals("anilist:21", RcloneMatchId.encode(anime, null))
    }
}

class RcloneThumbnailTest {
    @Test
    fun aDarkFrameIsBlackAndAnythingWithContentIsNot() {
        assertTrue(RcloneBlankFrame.isBlack(IntArray(100) { 0xFF000000.toInt() }))
        assertFalse(RcloneBlankFrame.isBlack(IntArray(100) { 0xFFFFFFFF.toInt() }))
        // A fade-in with a few bright pixels (a logo) is not black.
        assertFalse(RcloneBlankFrame.isBlack(IntArray(100) { if (it < 5) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }))
        assertFalse(RcloneBlankFrame.isBlack(IntArray(0)))
    }

    @Test
    fun theOldestEntriesGoFirstUntilTheCacheFits() {
        val files = listOf(ArtFileInfo("a", 100, 3), ArtFileInfo("b", 100, 1), ArtFileInfo("c", 100, 2))
        assertEquals(emptyList(), RcloneLru.evictions(files, 1000))
        assertEquals(listOf("b"), RcloneLru.evictions(files, 200))
        assertEquals(listOf("b", "c"), RcloneLru.evictions(files, 100))
    }

    @Test
    fun thePlanTriesTenSecondsThenAMinuteThenTheStart() {
        assertEquals(listOf(10_000L, 60_000L, 0L), RcloneThumbPlan.POSITIONS_MS)
        assertEquals(2, RcloneThumbPlan.MAX_PARALLEL)
        assertEquals(200L * 1024 * 1024, RcloneThumbPlan.CACHE_CAP_BYTES)
    }
}

class RcloneArtDiskCacheTest {
    private val store = ArtMemoryStore()
    private var clock = 0L

    @Test
    fun bytesComeBackAsWritten() {
        val cache = RcloneArtDiskCache(store, { clock++ })
        val bytes = ByteArray(40) { (it * 7).toByte() }
        cache.write("k", bytes)
        assertContentEquals(bytes, cache.read("k"))
        assertNull(cache.read("other"))
    }

    @Test
    fun anEmptyResultIsRemembered() {
        val cache = RcloneArtDiskCache(store, { clock++ })
        cache.writeEmpty("k")
        assertContentEquals(ByteArray(0), cache.read("k"))
    }

    @Test
    fun theLeastRecentlyUsedEntryIsDroppedWhenTheCapIsReached() {
        // 20 bytes are 28 base64 characters; two of them do not fit under 40.
        val cache = RcloneArtDiskCache(store, { clock++ }, capBytes = 40)
        cache.write("first", ByteArray(20) { 1 })
        cache.write("second", ByteArray(20) { 2 })
        assertNull(cache.read("first"))
        assertContentEquals(ByteArray(20) { 2 }, cache.read("second"))
    }

    @Test
    fun readingKeepsAnEntryAliveLongerThanAnUntouchedOne() {
        val cache = RcloneArtDiskCache(store, { clock++ }, capBytes = 60)
        cache.write("a", ByteArray(20) { 1 })
        cache.write("b", ByteArray(20) { 2 })
        cache.read("a")
        cache.write("c", ByteArray(20) { 3 })
        assertNotNull(cache.read("a"))
        assertNull(cache.read("b"))
    }
}

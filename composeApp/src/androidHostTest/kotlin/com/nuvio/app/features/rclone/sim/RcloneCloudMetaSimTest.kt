package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaLookupOutcome
import com.nuvio.app.features.library.LibrarySection
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.library.buildLibraryVerticalProjection
import com.nuvio.app.features.library.cloudCardLine
import com.nuvio.app.features.rclone.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test

private class MemStore : RcloneTextStore {
    val files = ConcurrentHashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

private class FakeTitle(
    val key: String,
    val tmdbId: Int,
    val tv: Boolean,
    val name: String,
    val year: Int,
    val imdb: String,
    val genres: List<String>,
    val seasonPosters: List<String> = emptyList(),
)

/** A local server standing in for TMDB search and for the addon metadata. Every request is counted. */
private class FakeServices : AutoCloseable {
    val server = MockWebServer()
    val searches = AtomicInteger()
    val metas = AtomicInteger()
    val metaIds = CopyOnWriteArrayList<String>()
    val queries = CopyOnWriteArrayList<String>()
    val titles = ConcurrentHashMap<String, FakeTitle>()
    @Volatile var searchStatus = 200
    @Volatile var searchDelayMs = 0L
    val throttleNextMeta = AtomicBoolean(false)
    @Volatile var retryAfterSeconds = 2

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/3/search/multi") -> {
                        searches.incrementAndGet()
                        if (searchStatus != 200) return MockResponse().setResponseCode(searchStatus)
                        val query = URLDecoder.decode(path.substringAfter("query=").substringBefore("&"), "UTF-8")
                        queries += query
                        val title = titles[query.lowercase()]
                        val results = if (title == null) "" else {
                            val kind = if (title.tv) "tv" else "movie"
                            val nameKey = if (title.tv) "name" else "title"
                            val dateKey = if (title.tv) "first_air_date" else "release_date"
                            """{"id":${title.tmdbId},"media_type":"$kind","$nameKey":"${title.name}","$dateKey":"${title.year}-01-01","poster_path":"/${title.tmdbId}.jpg"}"""
                        }
                        if (searchDelayMs > 0) Thread.sleep(searchDelayMs)
                        MockResponse().setBody("""{"results":[$results]}""")
                    }
                    path.startsWith("/meta/") -> {
                        metas.incrementAndGet()
                        val id = path.removePrefix("/meta/").substringBefore('?')
                        metaIds += id
                        if (throttleNextMeta.getAndSet(false)) {
                            return MockResponse().setResponseCode(429).setHeader("Retry-After", retryAfterSeconds.toString())
                        }
                        val title = titles.values.firstOrNull { it.imdb == id } ?: return MockResponse().setResponseCode(404)
                        val posters = title.seasonPosters.mapIndexed { i, p -> "\"${i + 1}\":\"$p\"" }.joinToString(",")
                        val genres = title.genres.joinToString(",") { "\"$it\"" }
                        MockResponse().setBody(
                            """{"name":"${title.name}","releaseInfo":"${title.year}","poster":"http://meta.example/${title.imdb}.jpg","genres":[$genres],"seasonPosters":{$posters}}""",
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    private val base: String get() = server.url("/").toString()

    fun add(title: FakeTitle) {
        titles[title.key] = title
    }

    fun imdbOf(tmdbId: String): String? = titles.values.firstOrNull { it.tmdbId.toString() == tmdbId }?.imdb

    class Reply(val code: Int, val text: String)

    suspend fun get(url: String): Reply = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 30_000
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            Reply(code, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    /** The app side of the seam: TMDB search over HTTP to this server. */
    suspend fun tmdb(url: String): String {
        val reply = get(url.replace("https://api.themoviedb.org/3/", base + "3/").replace(" ", "%20"))
        if (reply.code != 200) throw IOException("HTTP ${reply.code}")
        return reply.text
    }

    /** The app side of the seam: one title's metadata, 429 mapped to a backoff like MetaDetailsRepository does. */
    suspend fun meta(type: String, id: String): MetaLookupOutcome {
        val reply = get(base + "meta/" + id)
        return when (reply.code) {
            200 -> {
                val json = Json.parseToJsonElement(reply.text).jsonObject
                MetaLookupOutcome.Loaded(
                    MetaDetails(
                        id = id,
                        type = type,
                        name = json["name"]!!.jsonPrimitive.content,
                        poster = json["poster"]?.jsonPrimitive?.content,
                        releaseInfo = json["releaseInfo"]?.jsonPrimitive?.content,
                        genres = (json["genres"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content },
                        seasonPosters = (json["seasonPosters"] as? JsonObject).orEmpty().entries.associate { it.key.toInt() to it.value.jsonPrimitive.content },
                    ),
                )
            }
            429 -> MetaLookupOutcome.Throttled(RcloneCloudMeta.now() + retryAfterSeconds * 1000L)
            else -> MetaLookupOutcome.Failed
        }
    }

    override fun close() = server.shutdown()
}

/**
 * Metadata for cloud cards, scenarios M1 to M8 of DESIGN.md section 6c, with a local HTTP server instead of TMDB and the
 * addon (no rclone needed). The real RcloneArt (matching, caching), RcloneArtOnline (requests, parsing),
 * RcloneCloudMeta (queue, backoff) and RcloneMetaStore run. Each scenario prints "SCENARIO Mn ok".
 */
class RcloneCloudMetaSimTest {
    private lateinit var services: FakeServices
    private val artStore = MemStore()
    private val metaStore = MemStore()

    @Before
    fun setUp() {
        services = FakeServices()
        artStore.files.clear()
        metaStore.files.clear()
        RcloneArt.testStore = artStore
        RcloneMetaStore.testStore = metaStore
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.resetForTests()
        RcloneCloudMeta.minGapMs = 0
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url -> services.tmdb(url) },
            post = { _, _ -> throw IOException("AniList is not part of these scenarios") },
            tmdbKey = "k",
            imdbFor = { candidate -> services.imdbOf(candidate.id) },
        )
        RcloneCloudMeta.fetch = { type, id -> services.meta(type, id) }
    }

    @After
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArt.testStore = null
        RcloneMetaStore.testStore = null
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.fetch = { type, id -> MetaDetailsRepository.fetchLightweight(type, id) }
        RcloneCloudMeta.minGapMs = RcloneCloudMeta.DEFAULT_MIN_GAP_MS
        services.close()
    }

    private fun cards(vararg paths: String): List<CloudCard> =
        RcloneCloudLibrary.build(paths.map { RcloneLiveLogic.hitFor("r", it, 1) }, emptyList(), listOf("r"), RcloneBrowseState())

    private val heat = FakeTitle("heat", 949, false, "Heat", 1995, "tt0113277", listOf("Action", "Crime"))

    @Test
    fun m1_aFilmCostsOneSearchAndOneFetchAndASecondFileOfItCostsNone() = runBlocking {
        services.add(heat)
        val card = cards("Heat (1995).mkv").single()
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(1, services.searches.get())
        assertEquals(1, services.metas.get())
        assertEquals(listOf("Action", "Crime"), meta.genres)
        assertEquals("1995", meta.releaseInfo)
        assertNotNull(meta.poster)
        val second = cards("Heat (1995) 1080p.mkv").single()
        val meta2 = assertNotNull(RcloneCloudMeta.enrich(second))
        assertEquals(second.id, meta2.showId)
        assertEquals(1, services.searches.get(), "the second file of the title asks nothing")
        assertEquals(1, services.metas.get())
        RcloneMetaStore.forgetMemory()
        assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(1, services.searches.get(), "a restart reads the stored record")
        assertEquals(1, services.metas.get())
        scenario("M1", "Heat (1995): 1 search, 1 fetch, poster+genres+year; second file and a restart: 0 requests")
    }

    @Test
    fun m2_aSeriesFolderIsLookedUpByItsFolderNameOnce() = runBlocking {
        services.add(FakeTitle("show", 1396, true, "Show", 2020, "tt0903747", listOf("Drama"), listOf("s1.jpg", "s2.jpg")))
        val card = cards(
            "Show (2020)/Season 1/S01E01.mkv", "Show (2020)/Season 1/S01E02.mkv", "Show (2020)/Season 2/S02E01.mkv",
        ).single()
        assertEquals(CloudCardKind.Series, card.kind)
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(1, services.searches.get())
        assertEquals(1, services.metas.get())
        assertEquals(listOf("Drama"), meta.genres)
        assertEquals(setOf(1, 2), meta.seasonPosters.keys)
        assertEquals(3, card.episodeCount, "the episodes stay the cloud's own files")
        scenario("M2", "Show (2020) with two season folders: 1 lookup by folder name, 1 fetch, genres and season posters, episodes unchanged")
    }

    @Test
    fun m3_anIdInTheFolderNameSkipsTheSearch() = runBlocking {
        services.add(FakeTitle("matrix", 603, false, "The Matrix", 1999, "tt0133093", listOf("Sci-Fi")))
        val card = cards("Movie {imdb-tt0133093}/Movie.mkv").single()
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(0, services.searches.get())
        assertEquals(listOf("tt0133093"), services.metaIds.toList())
        assertEquals(listOf("Sci-Fi"), meta.genres)
        scenario("M3", "Movie {imdb-tt0133093}: no search request, one direct fetch by that id")
    }

    @Test
    fun m4_aFailingServerLeavesThePlainCardAndCachesNothingThenRecovers() = runBlocking {
        services.add(heat)
        services.searchStatus = 500
        lateinit var list: List<CloudCard>
        val built = measureTimeMillis { list = cards("Heat (1995).mkv") }
        assertTrue(built < 100, "the card is there at once, not after the lookup ($built ms)")
        val card = list.single()
        assertNull(RcloneCloudMeta.enrich(card))
        assertTrue(artStore.files.isEmpty(), "an error is not remembered as a miss: ${artStore.files.keys}")
        assertTrue(RcloneMetaStore.all.value.isEmpty())
        services.searchStatus = 200
        services.searchDelayMs = 300
        RcloneCloudMeta.request(card)
        assertNull(RcloneMetaStore.all.value[card.id], "the poster arrives later, not with the request")
        withTimeout(30_000) { RcloneCloudMeta.awaitIdle() }
        assertNotNull(RcloneMetaStore.all.value[card.id])
        scenario("M4", "500 from the server: card built in ${built} ms, nothing cached as a miss; slow answer arrives later through the flow; next run recovers")
    }

    @Test
    fun m5_aThrottledProviderIsAskedOnceUntilItsBackoffEnds() = runBlocking {
        services.add(FakeTitle("alpha film", 1, false, "Alpha Film", 2001, "tt0000001", listOf("Drama")))
        services.add(FakeTitle("beta film", 2, false, "Beta Film", 2002, "tt0000002", listOf("Comedy")))
        services.retryAfterSeconds = 2
        services.throttleNextMeta.set(true)
        val list = cards("Alpha Film (2001).mkv", "Beta Film (2002).mkv")
        list.forEach(RcloneCloudMeta::request)
        delay(1_000)
        assertEquals(1, services.metas.get(), "only the throttled request until the backoff ends")
        withTimeout(30_000) { RcloneCloudMeta.awaitIdle() }
        assertEquals(3, services.metas.get(), "after the backoff: the retry and the second card")
        assertTrue(list.all { RcloneMetaStore.all.value[it.id] != null })
        scenario("M5", "429 with Retry-After 2 s: 1 request in the first second, the second card waited, 3 requests in all")
    }

    @Test
    fun m6_anUnmatchedNameIsOneRememberedMiss() = runBlocking {
        val card = cards("Zzyzx Qwerty Plonk (2011).mkv").single()
        assertNull(RcloneCloudMeta.enrich(card))
        assertNull(RcloneCloudMeta.enrich(card))
        assertEquals(1, services.searches.get(), "the miss is cached, the repeat asks nothing")
        assertEquals(1, artStore.files.size)
        assertEquals(0, services.metas.get())
        assertTrue(card.title.startsWith("Zzyzx"), "the card stays a plain parsed card")
        scenario("M6", "garbage name: 1 search, miss cached, 0 requests on repeat, plain card")
    }

    @Test
    fun m7_twentyVisibleCardsCostOneRequestPerTitleWithAtMostTwoInFlight() = runBlocking {
        RcloneCloudMeta.minGapMs = 20
        val names = listOf("Alpha Film" to 2001, "Beta Movie" to 2002, "Gamma Picture" to 2003, "Delta Feature" to 2004, "Epsilon Story" to 2005)
        names.forEachIndexed { i, (name, year) ->
            services.add(FakeTitle(name.lowercase(), 100 + i, false, name, year, "tt00001${i}0", listOf("G$i")))
        }
        val paths = names.flatMap { (name, year) -> listOf("720p", "1080p", "WEB-DL", "x265").map { "$name ($year) $it.mkv" } }
        val list = cards(*paths.toTypedArray())
        assertEquals(20, list.size)
        list.forEach(RcloneCloudMeta::request)
        withTimeout(60_000) { RcloneCloudMeta.awaitIdle() }
        assertEquals(5, services.searches.get(), "one search per title, not per file")
        assertEquals(5, services.metas.get(), "one fetch per title")
        assertTrue(RcloneCloudMeta.peakInFlight <= RcloneCloudMeta.CONCURRENCY, "in flight: ${RcloneCloudMeta.peakInFlight}")
        assertTrue(list.all { RcloneMetaStore.all.value[it.id] != null })
        scenario("M7", "20 cards of 5 titles: 5 searches, 5 fetches, peak ${RcloneCloudMeta.peakInFlight} in flight (limit 2)")
    }

    @Test
    fun m8_theGenreAndYearFiltersFillUpAsMetadataArrives() = runBlocking {
        services.add(heat)
        services.add(FakeTitle("alien", 348, false, "Alien", 1979, "tt0078748", listOf("Horror", "Sci-Fi")))
        val list = cards("Heat (1995).mkv", "Alien (1979).mkv", "Qwxzy Plonk Zzyx.mkv")
        fun projection() = buildLibraryVerticalProjection(
            sections = listOf(LibrarySection("cloud", "Cloud", list.map { it.toLibraryItem(RcloneMetaStore.all.value[it.id]) })),
            sourceMode = LibrarySourceMode.LOCAL,
            selectedSectionKey = null,
            selectedType = null,
            sortOption = LibrarySortOption.DEFAULT,
        )
        assertTrue(projection().availableGenres.isEmpty(), "no genre before any metadata")
        list.forEach { RcloneCloudMeta.enrich(it) }
        val after = projection()
        assertEquals(listOf("Action", "Crime", "Horror", "Sci-Fi"), after.availableGenres.map { it.key })
        assertTrue(after.availableGenres.all { it.count == 1 })
        assertEquals(listOf("1995", "1979"), after.availableYears.map { it.key })
        val horror = buildLibraryVerticalProjection(
            sections = listOf(LibrarySection("cloud", "Cloud", list.map { it.toLibraryItem(RcloneMetaStore.all.value[it.id]) })),
            sourceMode = LibrarySourceMode.LOCAL,
            selectedSectionKey = null,
            selectedType = null,
            sortOption = LibrarySortOption.DEFAULT,
            selectedGenre = "Horror",
        )
        assertEquals(1, horror.entries.size)
        scenario("M8", "genre and year options list only enriched cards (4 genres, 2 years, the unmatched card adds none); Horror filter leaves 1")
    }
}

/**
 * Cards without a poster and the metadata that fills them, with the folder names of the 4.2.0 report ("127--29-Mar",
 * "126--29-Mar-Github-Roadmap", "122--15-Mar-Terraform-Workshop", each holding 1 to 3 .mp4 files) and a local server in place
 * of TMDB and the addon. The real RcloneArt, RcloneArtOnline, RcloneCloudMeta and RcloneMetaStore run.
 */
class RcloneCloudCardsSimTest {
    private lateinit var services: FakeServices
    private val artStore = MemStore()
    private val metaStore = MemStore()

    @Before
    fun setUp() {
        services = FakeServices()
        artStore.files.clear()
        metaStore.files.clear()
        RcloneArt.testStore = artStore
        RcloneMetaStore.testStore = metaStore
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.resetForTests()
        RcloneCloudMeta.minGapMs = 0
        installHooks("k")
        RcloneCloudMeta.fetch = { type, id -> services.meta(type, id) }
    }

    private fun installHooks(key: String) {
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url -> services.tmdb(url) },
            post = { _, _ -> throw IOException("AniList is not part of these scenarios") },
            tmdbKey = key,
            imdbFor = { candidate -> services.imdbOf(candidate.id) },
        )
    }

    @After
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArt.testStore = null
        RcloneMetaStore.testStore = null
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.fetch = { type, id -> MetaDetailsRepository.fetchLightweight(type, id) }
        RcloneCloudMeta.minGapMs = RcloneCloudMeta.DEFAULT_MIN_GAP_MS
        services.close()
    }

    private fun cards(vararg paths: String): List<CloudCard> =
        RcloneCloudLibrary.build(paths.map { RcloneLiveLogic.hitFor("Nuvio", it, 1) }, emptyList(), listOf("Nuvio"), RcloneBrowseState())

    private val course = arrayOf(
        "127--29-Mar/Recording 1.mp4", "127--29-Mar/Recording 2.mp4",
        "126--29-Mar-Github-Roadmap/Github Roadmap.mp4",
        "122--15-Mar-Terraform-Workshop/Terraform Workshop part 1.mp4",
        "122--15-Mar-Terraform-Workshop/Terraform Workshop part 2.mp4",
        "122--15-Mar-Terraform-Workshop/Terraform Workshop part 3.mp4",
        "127--29-Mar/127--29-Mar.mp4",
    )

    @Test
    fun k1_courseFoldersBecomeCardsThatAskNothingOnline() = runBlocking {
        val list = cards(*course)
        for (card in list) println("CARD kind=${card.kind} title=\"${card.title}\" year=${card.year} videos=${card.videos} path=${card.path}")
        assertTrue(list.isNotEmpty())
        assertTrue(list.all { it.title.isNotBlank() })
        list.forEach { card ->
            assertNull(RcloneCloudMeta.enrich(card), "${card.title} must not match anything")
            val line = cloudCardLine(card.year?.toString(), null, if (card.videos > 0) "${card.videos} videos" else null)
            assertTrue(line != "Unknown", "the line under ${card.title} is \"$line\"")
        }
        println("QUERIES ${services.queries.toList()}")
        assertEquals(emptyList(), services.queries.toList(), "no search for a folder named by a date or a number")
        assertEquals(0, services.metas.get())
        scenario("K1", "course folders: ${list.size} cards (${list.groupBy { it.kind }.mapValues { it.value.size }}), 0 searches, 0 fetches")
    }

    @Test
    fun k2_aFilmFolderGetsAPosterCard() = runBlocking {
        services.add(FakeTitle("dune", 438631, false, "Dune", 2021, "tt1160419", listOf("Sci-Fi", "Adventure")))
        val card = cards("Dune (2021)/Dune.2021.mkv").single()
        assertEquals(CloudCardKind.Movie, card.kind)
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(listOf("Dune"), services.queries.toList())
        assertNotNull(meta.poster)
        val item = card.toLibraryItem(meta)
        assertNotNull(item.poster, "the grid card carries the poster")
        assertEquals("2021", item.releaseInfo)
        scenario("K2", "Dune (2021)/Dune.2021.mkv: 1 search for \"Dune\", poster ${meta.poster}")
    }

    @Test
    fun k3_aSeriesFolderWithSeasonsGetsASeriesCardWithAPoster() = runBlocking {
        services.add(FakeTitle("severance", 95396, true, "Severance", 2022, "tt11280740", listOf("Drama"), listOf("s1.jpg", "s2.jpg")))
        val card = cards(
            "Severance (2022)/Season 1/Severance.S01E01.mkv", "Severance (2022)/Season 1/Severance.S01E02.mkv",
            "Severance (2022)/Season 2/Severance.S02E01.mkv",
        ).single()
        assertEquals(CloudCardKind.Series, card.kind)
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertNotNull(meta.poster)
        assertEquals(setOf(1, 2), meta.seasonPosters.keys)
        assertNotNull(card.toLibraryItem(meta).poster)
        assertEquals(1, services.searches.get())
        scenario("K3", "Severance (2022) with 2 season folders: Series card, 1 search, poster and 2 season posters")
    }

    @Test
    fun k4_aMissingTmdbKeyIsNotRememberedAsAMiss() = runBlocking {
        services.add(FakeTitle("dune", 438631, false, "Dune", 2021, "tt1160419", listOf("Sci-Fi")))
        installHooks("")
        val card = cards("Dune (2021)/Dune.2021.mkv").single()
        assertNull(RcloneCloudMeta.enrich(card))
        assertEquals(0, services.searches.get(), "no key, no request")
        assertTrue(artStore.files.isEmpty(), "a missing key is not cached as a week-long miss: ${artStore.files.keys}")
        installHooks("k")
        assertNotNull(RcloneCloudMeta.enrich(card), "with a key the same card matches at once")
        scenario("K4", "blank TMDB key: 0 requests, nothing cached; with a key the same card matches")
    }
}

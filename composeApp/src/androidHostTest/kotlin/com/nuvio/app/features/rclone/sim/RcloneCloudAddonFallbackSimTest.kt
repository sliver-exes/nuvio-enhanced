package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaLookupOutcome
import com.nuvio.app.features.rclone.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test

private class FbStore : RcloneTextStore {
    val files = ConcurrentHashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

private class FbTitle(val tv: Boolean, val name: String, val year: Int, val imdb: String, val tmdbId: Int, val genres: List<String>, val seasons: Int = 0)

/** A local server that is both a Cinemeta-style addon (catalog search and meta) and TMDB search. Every request is counted. */
private class FbServer : AutoCloseable {
    val server = MockWebServer()
    val addonSearches = CopyOnWriteArrayList<String>()
    val tmdbSearches = AtomicInteger()
    val metas = CopyOnWriteArrayList<String>()
    val titles = ConcurrentHashMap<String, FbTitle>()
    val base: String get() = server.url("/").toString()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/addon/catalog/") -> {
                        val type = path.removePrefix("/addon/catalog/").substringBefore('/')
                        val q = URLDecoder.decode(path.substringAfter("search=").substringBefore(".json"), "UTF-8")
                        addonSearches += "$type:$q"
                        val hit = titles[q.lowercase()]?.takeIf { it.tv == (type == "series") }
                        val metas = if (hit == null) "" else
                            """{"id":"${hit.imdb}","type":"$type","name":"${hit.name}","releaseInfo":"${hit.year}","poster":"http://img.example/${hit.imdb}.jpg"}"""
                        MockResponse().setBody("""{"metas":[$metas]}""")
                    }
                    path.startsWith("/addon/meta/") -> {
                        val id = path.removePrefix("/addon/meta/").substringAfter('/').substringBefore(".json")
                        metas += id
                        val t = titles.values.firstOrNull { it.imdb == id } ?: return MockResponse().setResponseCode(404)
                        val seasons = (1..t.seasons).joinToString(",") { "\"$it\":\"http://img.example/${t.imdb}-s$it.jpg\"" }
                        val genres = t.genres.joinToString(",") { "\"$it\"" }
                        MockResponse().setBody(
                            """{"name":"${t.name}","releaseInfo":"${t.year}","poster":"http://img.example/${t.imdb}.jpg","genres":[$genres],"seasonPosters":{$seasons}}""",
                        )
                    }
                    path.startsWith("/3/search/multi") -> {
                        tmdbSearches.incrementAndGet()
                        val q = URLDecoder.decode(path.substringAfter("query=").substringBefore("&"), "UTF-8")
                        val t = titles[q.lowercase()]
                        val body = if (t == null) "" else {
                            val kind = if (t.tv) "tv" else "movie"
                            val nameKey = if (t.tv) "name" else "title"
                            val dateKey = if (t.tv) "first_air_date" else "release_date"
                            """{"id":${t.tmdbId},"media_type":"$kind","$nameKey":"${t.name}","$dateKey":"${t.year}-01-01","poster_path":"/${t.tmdbId}.jpg"}"""
                        }
                        MockResponse().setBody("""{"results":[$body]}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    fun add(title: FbTitle) {
        titles[title.name.lowercase()] = title
    }

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** The app side of the HTTP seam: addon URLs and TMDB URLs both end up on this server. */
    suspend fun http(url: String): String = get(url.replace("https://api.themoviedb.org/3/", base + "3/").replace(" ", "%20"))

    suspend fun meta(type: String, id: String): MetaLookupOutcome {
        val json = kotlinx.serialization.json.Json.parseToJsonElement(get(base + "addon/meta/$type/$id.json")).let {
            it as kotlinx.serialization.json.JsonObject
        }
        fun str(k: String) = (json[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
        return MetaLookupOutcome.Loaded(
            MetaDetails(
                id = id,
                type = type,
                name = str("name").orEmpty(),
                poster = str("poster"),
                releaseInfo = str("releaseInfo"),
                genres = (json["genres"] as? kotlinx.serialization.json.JsonArray).orEmpty().map { (it as kotlinx.serialization.json.JsonPrimitive).content },
                seasonPosters = (json["seasonPosters"] as? kotlinx.serialization.json.JsonObject).orEmpty().entries
                    .associate { it.key.toInt() to (it.value as kotlinx.serialization.json.JsonPrimitive).content },
            ),
        )
    }

    fun addon(): ManagedAddon {
        val url = base + "addon/manifest.json"
        return ManagedAddon(
            manifestUrl = url,
            manifest = AddonManifest(
                id = "fake.cinemeta",
                name = "Fake Cinemeta",
                description = "",
                version = "1",
                resources = listOf(AddonResource("catalog", listOf("movie", "series"))),
                types = listOf("movie", "series"),
                catalogs = listOf(
                    AddonCatalog("movie", "top", "Popular", extra = listOf(AddonExtraProperty("search"))),
                    AddonCatalog("series", "top", "Popular", extra = listOf(AddonExtraProperty("search"))),
                ),
                transportUrl = url,
            ),
        )
    }

    override fun close() = server.shutdown()
}

/**
 * Cloud posters without a TMDB key: the installed addons' catalog search stands in (RcloneArtOnline.searchAddons), then the
 * same metadata fetch as before. A local server is the addon and TMDB. The real RcloneArt, RcloneArtOnline, RcloneCloudMeta
 * and RcloneMetaStore run.
 */
class RcloneCloudAddonFallbackSimTest {
    private lateinit var fb: FbServer
    private val artStore = FbStore()
    private val metaStore = FbStore()

    private fun hooks(key: String) {
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url -> fb.http(url) },
            post = { _, _ -> throw IOException("AniList is not part of these scenarios") },
            tmdbKey = key,
            imdbFor = { candidate -> fb.titles.values.firstOrNull { it.tmdbId.toString() == candidate.id }?.imdb },
        )
    }

    @Before
    fun setUp() {
        fb = FbServer()
        artStore.files.clear()
        metaStore.files.clear()
        RcloneArt.testStore = artStore
        RcloneMetaStore.testStore = metaStore
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.resetForTests()
        RcloneCloudMeta.minGapMs = 0
        RcloneArtOnline.addonGapMs = 0
        RcloneArtOnline.addonSources = { listOf(fb.addon()) }
        RcloneCloudMeta.fetch = { type, id -> fb.meta(type, id) }
        hooks("")
    }

    @After
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArtOnline.addonSources = { com.nuvio.app.features.addons.AddonRepository.uiState.value.addons.filter { it.isActive } }
        RcloneArtOnline.addonGapMs = 300L
        RcloneArt.testStore = null
        RcloneMetaStore.testStore = null
        RcloneMetaStore.forgetMemory()
        RcloneCloudMeta.fetch = { type, id -> MetaDetailsRepository.fetchLightweight(type, id) }
        RcloneCloudMeta.minGapMs = RcloneCloudMeta.DEFAULT_MIN_GAP_MS
        fb.close()
    }

    private fun cards(vararg paths: String): List<CloudCard> =
        RcloneCloudLibrary.build(paths.map { RcloneLiveLogic.hitFor("Nuvio", it, 1) }, emptyList(), listOf("Nuvio"), RcloneBrowseState())

    @Test
    fun f1_noKey_aFilmFolderGetsAPosterFromTheAddon() = runBlocking {
        fb.add(FbTitle(false, "Dune", 2021, "tt1160419", 438631, listOf("Sci-Fi", "Adventure")))
        val card = cards("Dune (2021)/Dune.2021.mkv").single()
        assertEquals(CloudCardKind.Movie, card.kind)
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(0, fb.tmdbSearches.get(), "no key: TMDB is never asked")
        assertEquals(listOf("movie:Dune"), fb.addonSearches.toList())
        assertNotNull(card.toLibraryItem(meta).poster)
        assertEquals("2021", meta.releaseInfo)
        assertEquals(listOf("Sci-Fi", "Adventure"), meta.genres)
        assertEquals(listOf("tt1160419"), fb.metas.toList())
        scenario("F1", "no TMDB key, Dune (2021): 1 addon search, 0 TMDB, poster ${meta.poster}, year 2021, genres from the addon meta")
    }

    @Test
    fun f2_noKey_aSeriesFolderGetsASeriesCardWithSeasons() = runBlocking {
        fb.add(FbTitle(true, "Severance", 2022, "tt11280740", 95396, listOf("Drama"), seasons = 2))
        val card = cards(
            "Severance (2022)/Season 1/Severance.S01E01.mkv", "Severance (2022)/Season 1/Severance.S01E02.mkv",
            "Severance (2022)/Season 2/Severance.S02E01.mkv",
        ).single()
        assertEquals(CloudCardKind.Series, card.kind)
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(0, fb.tmdbSearches.get())
        assertEquals(listOf("series:Severance"), fb.addonSearches.toList(), "an episode name asks series catalogs only")
        assertNotNull(card.toLibraryItem(meta).poster)
        assertEquals(setOf(1, 2), meta.seasonPosters.keys)
        assertEquals(listOf("Drama"), meta.genres)
        assertEquals(3, card.episodeCount)
        scenario("F2", "no TMDB key, Severance (2022) with 2 season folders: Series card, 1 series search, poster, 2 season posters, 3 episodes")
    }

    @Test
    fun f3_noKey_courseFoldersCauseNoRequestAtAll() = runBlocking {
        fb.add(FbTitle(false, "Recording 1", 2000, "tt0000009", 9, emptyList()))
        val list = cards(
            "127--29-Mar/Recording 1.mp4", "127--29-Mar/Recording 2.mp4",
            "126--29-Mar-Github-Roadmap/Github Roadmap.mp4",
            "122--15-Mar-Terraform-Workshop/Terraform Workshop part 1.mp4",
            "122--15-Mar-Terraform-Workshop/Terraform Workshop part 2.mp4",
        )
        assertTrue(list.isNotEmpty())
        list.forEach { assertNull(RcloneCloudMeta.enrich(it)) }
        assertEquals(emptyList(), fb.addonSearches.toList())
        assertEquals(0, fb.tmdbSearches.get())
        assertEquals(0, fb.server.requestCount, "not one request reached the server")
        scenario("F3", "no TMDB key, ${list.size} course cards: 0 addon searches, 0 TMDB, 0 requests of any kind")
    }

    @Test
    fun f4_aKey_TmdbIsUsedFirstAndTheAddonIsNotSearched() = runBlocking {
        fb.add(FbTitle(false, "Dune", 2021, "tt1160419", 438631, listOf("Sci-Fi")))
        hooks("k")
        val card = cards("Dune (2021)/Dune.2021.mkv").single()
        val meta = assertNotNull(RcloneCloudMeta.enrich(card))
        assertEquals(1, fb.tmdbSearches.get())
        assertEquals(emptyList(), fb.addonSearches.toList(), "with a key the addon catalogs are not searched")
        assertNotNull(meta.poster)
        scenario("F4", "TMDB key set: 1 TMDB search, 0 addon catalog searches")
    }

    @Test
    fun f5_noKeyAndNoAddonIsNotRememberedAsAMiss() = runBlocking {
        RcloneArtOnline.addonSources = { emptyList() }
        val card = cards("Dune (2021)/Dune.2021.mkv").single()
        assertNull(RcloneCloudMeta.enrich(card))
        assertTrue(artStore.files.isEmpty(), "nothing cached as a week-long miss: ${artStore.files.keys}")
        RcloneArtOnline.addonSources = { listOf(fb.addon()) }
        fb.add(FbTitle(false, "Dune", 2021, "tt1160419", 438631, listOf("Sci-Fi")))
        assertNotNull(RcloneCloudMeta.enrich(card), "once an addon is installed the same card matches")
        scenario("F5", "no key and no addon: no request, nothing cached; after installing an addon the same card matches")
    }

    @Test
    fun f6_anUnknownTitleIsOneRememberedMissAndAFilmIsNotSearchedTwice() = runBlocking {
        val card = cards("Zzyzx Qwerty Plonk (2011).mkv").single()
        assertNull(RcloneCloudMeta.enrich(card))
        assertNull(RcloneCloudMeta.enrich(card))
        assertEquals(2, fb.addonSearches.size, "one movie and one series search for the first look, none for the repeat")
        scenario("F6", "unknown title: movie + series catalog searched once, miss cached, repeat asks nothing")
    }
}

package com.nuvio.app.features.rclone

import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.addons.httpPostJson
import com.nuvio.app.features.catalog.buildCatalogUrl
import com.nuvio.app.features.home.HomeCatalogParser
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Serializable
private data class TmdbSearchPage(val results: List<TmdbSearchHit> = emptyList())

@Serializable
private data class TmdbSearchHit(
    val id: Int = 0,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
)

@Serializable
private data class AniListReply(val data: AniListData? = null)

@Serializable
private data class AniListData(@SerialName("Page") val page: AniListPage? = null)

@Serializable
private data class AniListPage(val media: List<AniListHit> = emptyList())

@Serializable
private data class AniListHit(
    val id: Long = 0,
    val title: AniListTitle? = null,
    val seasonYear: Int? = null,
    val coverImage: AniListCover? = null,
)

@Serializable
private data class AniListTitle(val romaji: String? = null, val english: String? = null, val native: String? = null)

@Serializable
private data class AniListCover(val large: String? = null, val extraLarge: String? = null)

/**
 * Title search against the sources the app already talks to: TMDB for films and series (the app's own key
 * and settings) and AniList for anime. Both are metadata services, never rclone, so they do not count against
 * the cloud rate limit. Failures throw; "no result" is an empty list.
 */
/** Test seam: replaces the HTTP calls, the TMDB key and the TMDB-to-IMDb step of [RcloneArtOnline]. Null in the app. */
internal class ArtOnlineTestHooks(
    val get: suspend (url: String) -> String,
    val post: suspend (url: String, body: String) -> String,
    val tmdbKey: String,
    val imdbFor: suspend (ArtCandidate) -> String?,
)

internal object RcloneArtOnline {
    /** Set by tests only; the app never sets it. */
    internal var testHooks: ArtOnlineTestHooks? = null

    private suspend fun fetchText(url: String): String = testHooks?.get?.invoke(url) ?: httpGetText(url)

    private suspend fun postText(url: String, body: String): String = testHooks?.post?.invoke(url, body) ?: httpPostJson(url, body)

    private val json = Json { ignoreUnknownKeys = true }
    private const val TMDB_POSTER = "https://image.tmdb.org/t/p/w342"
    private const val ANILIST = "https://graphql.anilist.co"
    private const val ANILIST_QUERY =
        "query(\$s: String) { Page(perPage: 6) { media(search: \$s, type: ANIME, sort: SEARCH_MATCH) " +
            "{ id title { romaji english native } seasonYear coverImage { large extraLarge } } } }"

    suspend fun searchTmdb(title: String): List<ArtCandidate> {
        // No key is not "no match": thrown, so RcloneArt does not remember a week-long miss for every title.
        val key = (testHooks?.tmdbKey ?: TmdbSettingsRepository.effectiveApiKey()).takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("No TMDB API key")
        val url = buildTmdbUrl(
            endpoint = "search/multi",
            apiKey = key,
            query = mapOf("query" to title, "include_adult" to "false", "language" to "en-US", "page" to "1"),
        )
        val page = json.decodeFromString<TmdbSearchPage>(fetchText(url))
        return page.results.mapNotNull { hit ->
            val media = when (hit.mediaType) {
                "movie" -> ArtMedia.Movie
                "tv" -> ArtMedia.Tv
                else -> return@mapNotNull null
            }
            val main = (if (media == ArtMedia.Movie) hit.title else hit.name) ?: return@mapNotNull null
            val original = if (media == ArtMedia.Movie) hit.originalTitle else hit.originalName
            val date = if (media == ArtMedia.Movie) hit.releaseDate else hit.firstAirDate
            ArtCandidate(
                source = "tmdb",
                id = hit.id.toString(),
                media = media,
                title = main,
                altTitles = listOfNotNull(original).filter { it != main },
                year = date?.take(4)?.toIntOrNull(),
                posterUrl = hit.posterPath?.takeIf { it.isNotBlank() }?.let { TMDB_POSTER + it },
            )
        }.take(8)
    }

    /** True when TMDB can be searched: the user's key or the one compiled into the build. */
    private fun hasTmdbKey(): Boolean =
        (testHooks?.tmdbKey ?: TmdbSettingsRepository.effectiveApiKey()).isNotBlank()

    /** Test seam: the addons asked when there is no TMDB key. The app reads the installed, enabled addons. */
    internal var addonSources: () -> List<ManagedAddon> = { AddonRepository.uiState.value.addons.filter { it.isActive } }

    /** Minimum time between two addon searches (the slow lane); tests set it to 0. */
    internal var addonGapMs: Long = ADDON_GAP_MS
    private const val ADDON_GAP_MS = 300L
    private const val ADDON_RESULTS = 8
    private val addonGate = Mutex()
    private var lastAddonStart = 0L

    private fun searchableCatalogs(type: String): List<Pair<ManagedAddon, com.nuvio.app.features.addons.AddonCatalog>> =
        addonSources().mapNotNull { addon -> addon.manifest?.let { addon to it } }.flatMap { (addon, manifest) ->
            manifest.catalogs
                .filter { catalog ->
                    catalog.type == type &&
                        catalog.extra.any { it.name == "search" } &&
                        catalog.extra.none { it.isRequired && it.name != "search" }
                }
                .map { addon to it }
        }

    /**
     * The no-TMDB path: the installed addons' catalog search, the same URL builder and parser Search uses
     * ([buildCatalogUrl], [HomeCatalogParser]). An episode name asks series catalogs only; any other name asks movie
     * catalogs and, when they hold no fitting title, series catalogs. Only IMDb-style ids ("tt...") are kept: the title
     * page and the stream matching key on them. Throws when no addon can search at all, so nothing is remembered as a miss.
     */
    suspend fun searchAddons(query: ArtQuery): List<ArtCandidate> {
        val types = if (query.isEpisode) listOf("series") else listOf("movie", "series")
        val lists = types.map { it to searchableCatalogs(it) }
        if (lists.all { it.second.isEmpty() }) throw IllegalStateException("No TMDB API key and no addon with search")
        val found = ArrayList<ArtCandidate>()
        var failed = 0
        for ((type, catalogs) in lists) {
            for ((addon, catalog) in catalogs) {
                val manifest = addon.manifest ?: continue
                val url = buildCatalogUrl(manifest.transportUrl, type, catalog.id, genre = null, search = query.title, skip = null)
                // One dead addon must not end the lookup: the next one is tried.
                val items = try {
                    val payload = addonGate.withLock {
                        val wait = lastAddonStart + addonGapMs - LibraryClock.nowEpochMs()
                        if (wait > 0) delay(wait)
                        lastAddonStart = LibraryClock.nowEpochMs()
                        fetchText(url)
                    }
                    HomeCatalogParser.parseCatalogResponse(payload, maxItems = ADDON_RESULTS).items
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    continue
                }
                items.forEach { meta ->
                    if (!meta.id.startsWith("tt")) return@forEach
                    found += ArtCandidate(
                        source = "addon",
                        id = meta.id,
                        media = if (type == "movie") ArtMedia.Movie else ArtMedia.Tv,
                        title = meta.name,
                        altTitles = emptyList(),
                        year = (meta.releaseInfo ?: meta.rawReleaseDate)?.take(4)?.toIntOrNull(),
                        posterUrl = meta.poster?.takeIf { it.isNotBlank() },
                    )
                }
                if (RcloneMatcher.best(query, found) != null) return found
            }
        }
        // Every addon that was asked failed and nothing was found: the caller remembers a short miss, not a 7-day one.
        if (failed > 0 && found.isEmpty()) throw AddonSearchFailed()
        return found
    }

    /** TMDB when a key exists, otherwise the installed addons. */
    private suspend fun searchTitles(query: ArtQuery): List<ArtCandidate> =
        if (hasTmdbKey()) searchTmdb(query.title) else searchAddons(query)

    suspend fun searchAniList(title: String): List<ArtCandidate> {
        val body = buildJsonObject {
            put("query", ANILIST_QUERY)
            putJsonObject("variables") { put("s", title) }
        }.toString()
        val reply = json.decodeFromString<AniListReply>(postText(ANILIST, body))
        return reply.data?.page?.media.orEmpty().mapNotNull { hit ->
            val names = listOfNotNull(hit.title?.english, hit.title?.romaji, hit.title?.native).distinct()
            val main = names.firstOrNull() ?: return@mapNotNull null
            ArtCandidate(
                source = "anilist",
                id = hit.id.toString(),
                media = ArtMedia.Anime,
                title = main,
                altTitles = names.drop(1),
                year = hit.seasonYear,
                posterUrl = hit.coverImage?.let { it.large ?: it.extraLarge },
            )
        }
    }

    /** Candidates for an automatic lookup: AniList first for anime-looking names, then TMDB. */
    suspend fun candidates(query: ArtQuery): List<ArtCandidate> {
        if (query.anime) {
            val animeResult = runCatching { searchAniList(query.title) }
            val anime = animeResult.getOrDefault(emptyList())
            if (RcloneMatcher.best(query, anime) != null) return anime
            val all = anime + searchTitles(query)
            // A failed AniList call (a rate limit, say) is not "no match": let the caller see it, so a miss is not
            // remembered for a week.
            val failure = animeResult.exceptionOrNull()
            if (failure != null && RcloneMatcher.best(query, all) == null) throw failure
            return all
        }
        return searchTitles(query)
    }

    /** What "Not this?" shows: both sources, no threshold. */
    suspend fun searchBoth(title: String): List<ArtCandidate> {
        val tmdb = runCatching {
            if (hasTmdbKey()) searchTmdb(title) else searchAddons(ArtQuery(title, null, null, null, false))
        }.getOrDefault(emptyList())
        val anime = runCatching { searchAniList(title) }.getOrDefault(emptyList())
        return tmdb.take(6) + anime.take(4)
    }

    /** The IMDb id of a TMDB title, for the stream matching; null when TMDB does not know it. */
    suspend fun imdbIdFor(candidate: ArtCandidate): String? {
        if (candidate.source == "addon") return candidate.id.takeIf { it.startsWith("tt") }
        testHooks?.let { return it.imdbFor(candidate) }
        if (candidate.source != "tmdb") return null
        val id = candidate.id.toIntOrNull() ?: return null
        return runCatching {
            TmdbService.tmdbToImdb(id, if (candidate.media == ArtMedia.Movie) "movie" else "tv")
        }.getOrNull()
    }
}

/** Every addon asked for a title search failed (and none found anything): worth trying again within the hour. */
internal class AddonSearchFailed : Exception("every addon search failed")

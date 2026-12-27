package com.nuvio.app.features.rclone

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.addons.httpPostJson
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
            val all = anime + searchTmdb(query.title)
            // A failed AniList call (a rate limit, say) is not "no match": let the caller see it, so a miss is not
            // remembered for a week.
            val failure = animeResult.exceptionOrNull()
            if (failure != null && RcloneMatcher.best(query, all) == null) throw failure
            return all
        }
        return searchTmdb(query.title)
    }

    /** What "Not this?" shows: both sources, no threshold. */
    suspend fun searchBoth(title: String): List<ArtCandidate> {
        val tmdb = runCatching { searchTmdb(title) }.getOrDefault(emptyList())
        val anime = runCatching { searchAniList(title) }.getOrDefault(emptyList())
        return tmdb.take(6) + anime.take(4)
    }

    /** The IMDb id of a TMDB title, for the stream matching; null when TMDB does not know it. */
    suspend fun imdbIdFor(candidate: ArtCandidate): String? {
        testHooks?.let { return it.imdbFor(candidate) }
        if (candidate.source != "tmdb") return null
        val id = candidate.id.toIntOrNull() ?: return null
        return runCatching {
            TmdbService.tmdbToImdb(id, if (candidate.media == ArtMedia.Movie) "movie" else "tv")
        }.getOrNull()
    }
}

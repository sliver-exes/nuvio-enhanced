package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.player.skip.SimklIdResolver
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TRAKT_RATINGS_API_URL = "https://api.trakt.tv"

internal object TraktRatings : TrackingRatingProvider {
    private val log = Logger.withTag("TraktRatings")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val resolvingMutex = Mutex()
    private val resolving = mutableSetOf<String>()
    private val traktEpisodes = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())

    internal var traktEpisode: suspend (TrackingMediaReference) -> TraktEpisodeResolution = { media ->
        val episode = media.episode
        val season = episode?.season
        val contentId = media.catalog?.contentId ?: media.ids.imdb
        if (episode == null || season == null || contentId == null) {
            TraktEpisodeResolution.Unchanged
        } else {
            TraktEpisodeMappingService.resolveTraktEpisode(
                contentId = contentId,
                contentType = media.catalog?.contentType ?: "series",
                videoId = media.catalog?.videoId,
                season = season,
                episode = episode.number,
                episodeTitle = episode.title,
            )
        }
    }

    override val providerId = TrackingProviderId.TRAKT
    override val changes: Flow<Any?>
        get() = combine(TraktSyncRepository.state, traktEpisodes) { state, episodes -> state to episodes }

    // fork:tracking:season-rating - Trakt takes a season rating (the ratings list does not carry them, so a saved one
    // shows from the session's own record only).
    override val supportsSeasonRatings: Boolean get() = true

    override fun supports(media: TrackingMediaReference): Boolean =
        (media.traktIds() != null && (media.episode == null || media.episode.season != null)) ||
            media.animeRemapSource() != null // fork:tracking:anime-remap

    override fun rating(media: TrackingMediaReference): Double? {
        if (media.isSeasonRating()) return null // fork:tracking:season-rating
        TraktSyncRepository.ensureLoaded()
        val ratings = TraktSyncRepository.state.value.snapshot.ratings ?: return null
        val ids = media.traktIds() ?: return null
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) {
            knownTraktEpisode(media) ?: return null
        } else {
            null
        }
        return ratings.firstOrNull { it.matches(type, ids, episode?.first, episode?.second) }?.rating?.toDouble()
    }

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
        if (profileId != ProfileRepository.activeProfileId) return notFound()
        TraktSyncRepository.awaitLoaded()
        // fork:tracking:anime-remap - an anime known only by kitsu/mal/anilist/anidb ids goes through Simkl to its IMDb id
        // and, for a later cour, to the matching season
        var ids = media.traktIds()
        var remappedSeason: Int? = null
        if (ids == null) {
            val remap = remapAnime(media) ?: return notFound()
            ids = remap.first
            remappedSeason = remap.second
        }
        if (media.episode == null && media.kind != TrackingMediaKind.MOVIE) {
            val season = remappedSeason ?: media.ratingSeason
            if (season != null) return rateSeason(ids, season, rating) // fork:tracking:season-rating
        }
        if (remappedSeason != null) return notFound()
        val type = media.ratingType()
        val episode = if (type == TraktRatingType.EPISODE) resolveTraktEpisode(media) ?: return notFound() else null
        val authorization = TraktHistoryService.headers() ?: return notFound()
        val path = if (rating == null) "/sync/ratings/remove" else "/sync/ratings"
        val body = json.encodeToString(ratingRequest(type, ids.toDto(), rating, episode))
        val response = try {
            TraktHistoryService.http.send(
                "POST",
                "$TRAKT_RATINGS_API_URL$path",
                mapOf("Accept" to "application/json", "Content-Type" to "application/json") + authorization,
                body,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Trakt rating request failed: ${error.message}" }
            return notFound()
        }
        val result = response.body.takeIf(String::isNotBlank)
            ?.let { runCatching { json.decodeFromString<TraktHistoryResultDto>(it) }.getOrNull() }
        val counts = if (rating == null) result?.deleted else result?.added
        val succeeded = response.status in 200..299 &&
            result?.notFound.isEmpty() &&
            (rating == null || (counts?.movies ?: 0) + (counts?.shows ?: 0) + (counts?.episodes ?: 0) > 0)
        if (!succeeded) return notFound()
        TraktSyncRepository.commit(
            TraktMutationReceipt.RatingChanged(
                type = type,
                media = TraktSyncMedia(ids, media.title, media.year),
                rating = rating,
                ratedAtMs = TraktHistoryService.now(),
                season = episode?.first,
                number = episode?.second,
            ),
        )
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
        return TrackingMutationResult(attemptedCount = 1)
    }

    private suspend fun remapAnime(media: TrackingMediaReference): Pair<TraktSyncIds, Int?>? {
        val (source, id) = media.animeRemapSource() ?: return null
        val resolved = try {
            SimklIdResolver.resolveIds(source, id.toString(), "anime")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return null
        val imdb = resolved.imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) } ?: return null
        return TraktSyncIds(imdb = imdb) to resolved.tvdbSeason?.takeIf { it > 1 }
    }

    // fork:tracking:season-rating
    private suspend fun rateSeason(ids: TraktSyncIds, season: Int, rating: Int?): TrackingMutationResult {
        val authorization = TraktHistoryService.headers() ?: return notFound()
        val path = if (rating == null) "/sync/ratings/remove" else "/sync/ratings"
        val body = json.encodeToString(
            TraktRatingsRequestDto(
                shows = listOf(
                    TraktRatingMediaDto(
                        ids = ids.toDto(),
                        seasons = listOf(TraktRatingSeasonDto(number = season, rating = rating)),
                    ),
                ),
            ),
        )
        val response = try {
            TraktHistoryService.http.send(
                "POST",
                "$TRAKT_RATINGS_API_URL$path",
                mapOf("Accept" to "application/json", "Content-Type" to "application/json") + authorization,
                body,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Trakt season rating request failed: ${error.message}" }
            return notFound()
        }
        val result = response.body.takeIf(String::isNotBlank)
            ?.let { runCatching { json.decodeFromString<TraktHistoryResultDto>(it) }.getOrNull() }
        return if (response.status in 200..299 && result?.notFound.isEmpty()) {
            TrackingMutationResult(attemptedCount = 1)
        } else {
            notFound()
        }
    }

    override fun onEnabled() {
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    private fun knownTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val key = episodeKey(media) ?: return null
        traktEpisodes.value[key]?.let { return it }
        scope.launch {
            val shouldResolve = resolvingMutex.withLock { resolving.add(key) }
            if (!shouldResolve) return@launch
            try {
                resolveTraktEpisode(media)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            } finally {
                resolvingMutex.withLock { resolving.remove(key) }
            }
        }
        return null
    }

    private suspend fun resolveTraktEpisode(media: TrackingMediaReference): Pair<Int, Int>? {
        val episode = media.episode ?: return null
        val season = episode.season ?: return null
        val key = episodeKey(media) ?: return null
        traktEpisodes.value[key]?.let { return it }
        val resolved = when (val resolution = traktEpisode(media)) {
            TraktEpisodeResolution.Unchanged -> season to episode.number
            is TraktEpisodeResolution.Mapped -> resolution.entry.season to resolution.entry.episode
            TraktEpisodeResolution.Unavailable -> return null
        }
        traktEpisodes.update { it + (key to resolved) }
        return resolved
    }

    private fun episodeKey(media: TrackingMediaReference): String? {
        val episode = media.episode ?: return null
        return listOf(
            ProfileRepository.activeProfileId,
            media.stableKey,
            media.catalog?.videoId.orEmpty(),
            episode.season ?: return null,
            episode.number,
        ).joinToString("|")
    }

    private fun notFound() = TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
}

/** The id an anime without any Trakt-usable id can be resolved from, as `source to id`. */
private fun TrackingMediaReference.animeRemapSource(): Pair<String, Long>? {
    if (kind != TrackingMediaKind.ANIME || episode != null || traktIds() != null) return null
    return when {
        ids.kitsu != null -> "kitsu" to ids.kitsu
        ids.mal != null -> "mal" to ids.mal
        ids.anilist != null -> "anilist" to ids.anilist
        ids.anidb != null -> "anidb" to ids.anidb
        else -> null
    }
}

private fun TrackingMediaReference.isSeasonRating(): Boolean =
    ratingSeason != null && episode == null && kind != TrackingMediaKind.MOVIE

private fun TrackingMediaReference.ratingType(): TraktRatingType = when {
    episode != null -> TraktRatingType.EPISODE
    kind == TrackingMediaKind.MOVIE -> TraktRatingType.MOVIE
    else -> TraktRatingType.SHOW
}

private fun TrackingMediaReference.traktIds(): TraktSyncIds? =
    TraktSyncIds(
        trakt = ids.trakt?.toInt(),
        imdb = ids.imdb?.takeIf(String::isNotBlank),
        tmdb = ids.tmdb?.toInt(),
        tvdb = ids.tvdb?.toIntOrNull(),
    ).takeIf(TraktSyncIds::hasAnyId)

internal fun ratingRequest(
    type: TraktRatingType,
    ids: TraktSyncIdsDto,
    rating: Int?,
    episode: Pair<Int, Int>?,
): TraktRatingsRequestDto = when (type) {
    TraktRatingType.MOVIE -> TraktRatingsRequestDto(movies = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.SHOW -> TraktRatingsRequestDto(shows = listOf(TraktRatingMediaDto(ids = ids, rating = rating)))
    TraktRatingType.EPISODE -> {
        val (season, number) = requireNotNull(episode)
        TraktRatingsRequestDto(
            shows = listOf(
                TraktRatingMediaDto(
                    ids = ids,
                    seasons = listOf(TraktRatingSeasonDto(season, listOf(TraktRatingEpisodeDto(number, rating)))),
                ),
            ),
        )
    }
}

@Serializable
internal data class TraktRatingsRequestDto(
    @SerialName("movies") val movies: List<TraktRatingMediaDto>? = null,
    @SerialName("shows") val shows: List<TraktRatingMediaDto>? = null,
)

@Serializable
internal data class TraktRatingMediaDto(
    @SerialName("ids") val ids: TraktSyncIdsDto,
    @SerialName("rating") val rating: Int? = null,
    @SerialName("seasons") val seasons: List<TraktRatingSeasonDto>? = null,
)

@Serializable
internal data class TraktRatingSeasonDto(
    @SerialName("number") val number: Int,
    @SerialName("episodes") val episodes: List<TraktRatingEpisodeDto>? = null,
    @SerialName("rating") val rating: Int? = null, // fork:tracking:season-rating
)

@Serializable
internal data class TraktRatingEpisodeDto(
    @SerialName("number") val number: Int,
    @SerialName("rating") val rating: Int? = null,
)

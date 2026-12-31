package com.nuvio.app.features.player.skip

import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.core.logging.InAppLogger
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs

object SkipIntroRepository {

    // fork:player:skip-cache-lock
    private val cache = SynchronizedCache<String, List<SkipInterval>>()
    private val animeSkipShowIdCache = SynchronizedCache<String, String>()
    private const val NO_ID = "__none__"
    // fork:player:skip-timeouts - one slow provider must not hold the others back.
    private const val INTRO_DB_TIMEOUT_MS = 5_000L
    private const val ARM_LOOKUP_TIMEOUT_MS = 3_000L
    private const val ANISKIP_TIMEOUT_MS = 3_000L
    private const val ANIME_SKIP_TIMEOUT_MS = 3_000L

    private suspend fun timed(
        provider: String,
        timeoutMs: Long,
        onFailure: () -> Unit,
        block: suspend () -> List<SkipInterval>,
    ): List<SkipInterval> {
        val result = withTimeoutOrNull(timeoutMs) { block() }
        if (result == null) {
            onFailure()
            InAppLogger.warn("Player/SkipIntro", "$provider timed out after ${timeoutMs}ms")
            return emptyList()
        }
        return result
    }

    private fun List<SkipInterval>.hasOpeningSegment(): Boolean = any { segmentCategory(it.type) == "opening" }

    /** ARM entries for an IMDb id, used when Simkl cannot map an anime id. */
    private suspend fun armEntries(imdbId: String, onFailure: () -> Unit): List<ArmEntry> =
        withTimeoutOrNull(ARM_LOOKUP_TIMEOUT_MS) { SkipIntroApi.resolveImdbToAll(imdbId) }
            ?: emptyList<ArmEntry>().also {
                onFailure()
                InAppLogger.warn("Player/SkipIntro", "ARM resolve timed out imdb=$imdbId")
            }

    private suspend fun <T> armCall(block: suspend () -> T?): T? =
        withTimeoutOrNull(ARM_LOOKUP_TIMEOUT_MS) { block() }

    private val introDbConfigured: Boolean
        get() = IntroDbConfig.URL.isNotBlank()

    /** Resolves episode intervals from the video id scheme (IMDb, MAL or Kitsu). */ // fork:player:episode-intervals
    suspend fun getEpisodeSkipIntervals(
        videoId: String,
        season: Int,
        episode: Int,
        imdbFromContent: String?,
        requireSkipIntroEnabled: Boolean = true,
        durationSec: Int? = null,
    ): List<SkipInterval> = resolveEpisodeSkipIntervals(
        videoId, season, episode, imdbFromContent, requireSkipIntroEnabled, durationSec,
    ).withoutRecapOnFirstEpisode(season, episode)

    private suspend fun resolveEpisodeSkipIntervals(
        videoId: String,
        season: Int,
        episode: Int,
        imdbFromContent: String?,
        requireSkipIntroEnabled: Boolean,
        durationSec: Int?,
    ): List<SkipInterval> = when {
        videoId.startsWith("mal:") -> getSkipIntervalsForMal(
            malId = videoId.removePrefix("mal:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
            durationSec = durationSec,
            aniSkipNeedsLength = true,
        )
        videoId.startsWith("kitsu:") -> getSkipIntervalsForKitsu(
            kitsuId = videoId.removePrefix("kitsu:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
            durationSec = durationSec,
            aniSkipNeedsLength = true,
        )
        else -> getSkipIntervals(
            // Other id schemes (tmdb:, an addon's own) fall back to the title's IMDb id.
            imdbId = videoId.substringBefore(':').takeIf { it.startsWith("tt") }
                ?: imdbFromContent?.substringBefore(':')?.takeIf { it.startsWith("tt") },
            season = season,
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            durationSec = durationSec,
            aniSkipNeedsLength = true,
        )
    }

    suspend fun getMovieSkipIntervals(
        contentId: String?,
        videoId: String?,
        requireSkipIntroEnabled: Boolean = true,
    ): List<SkipInterval> {
        if (!introDbConfigured ||
            (requireSkipIntroEnabled && !PlayerSettingsRepository.uiState.value.skipIntroEnabled)
        ) return emptyList()
        val imdbId = resolveMovieSkipImdbId(
            contentId, videoId,
            resolveTmdb = { TmdbService.tmdbToImdb(it, "movie") },
            resolveAnime = { source, id -> SimklIdResolver.resolveIds(source, id)?.imdb },
        ) ?: return emptyList()
        val cacheKey = "movie:$imdbId"
        cache[cacheKey]?.let { return it }
        val data = SkipIntroApi.getIntroDbMovieSegments(imdbId) ?: return emptyList()
        return data.movieSkipIntervals().also { cache[cacheKey] = it }
    }

    suspend fun getSkipIntervals(
        imdbId: String?,
        season: Int,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        durationSec: Int? = null,
        aniSkipNeedsLength: Boolean = false,
    ): List<SkipInterval> = coroutineScope {
        if (imdbId == null) return@coroutineScope emptyList()
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) {
            InAppLogger.debug("Player/SkipIntro", "skip lookup disabled imdb=$imdbId s=$season e=$episode")
            return@coroutineScope emptyList()
        }

        val cacheKey = "$imdbId:$season:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let {
            InAppLogger.debug("Player/SkipIntro", "skip lookup cache hit imdb=$imdbId s=$season e=$episode count=${it.size}")
            return@coroutineScope it
        }
        InAppLogger.debug("Player/SkipIntro", "skip lookup imdb=$imdbId s=$season e=$episode introDb=$introDbConfigured animeSkip=${settings.animeSkipEnabled}")
        // A lookup with a failed request is not cached, so that it is tried again the next time.
        var complete = true
        val onFailure = { complete = false }

        val introDbDeferred = async {
            if (introDbConfigured) fetchFromIntroDb(imdbId, season, episode, onFailure) else emptyList()
        }
        // Resolve IMDB -> season-specific MAL/AniList via Simkl full_anime_seasons
        val simklIdsDeferred = async { SimklIdResolver.resolveIdsForImdbEpisode(imdbId, season, episode, onFailure) }
        // fork:player:skip-fast-path - IntroDB already has an opening: answer now, drop the Simkl lookup.
        val introDbFirst = introDbDeferred.await()
        if (introDbFirst.hasOpeningSegment()) {
            simklIdsDeferred.cancel()
            InAppLogger.debug("Player/SkipIntro", "skip lookup fast result imdb=$imdbId s=$season e=$episode count=${introDbFirst.size} provider=introdb")
            if (complete) cache[cacheKey] = introDbFirst
            return@coroutineScope introDbFirst
        }
        val simklIds = simklIdsDeferred.await()
        // fork:player:skip-arm - Simkl sometimes has no MAL id; ARM maps IMDb to MAL/AniList by season.
        val arm = if (simklIds?.mal == null || simklIds.anilist == null) armEntries(imdbId, onFailure) else emptyList()
        val armEntry = arm.firstOrNull { it.thetvdbSeason == season && it.thetvdbSeason != 0 }
            ?: arm.getOrNull(season - 1)
            ?: arm.singleOrNull()
        val malId = simklIds?.mal ?: armEntry?.myanimelist?.toString()
        val anilistId = simklIds?.anilist ?: armEntry?.anilist?.toString()
        InAppLogger.debug("Player/SkipIntro", "skip ids imdb=$imdbId simkl=${simklIds != null} arm=${arm.size} mal=${malId != null} anilist=${anilistId != null}")

        // Remap the TVDB episode number to the anime-entry-local episode number.
        val animeEpisode = if (simklIds != null) {
            val mapping = SimklIdResolver.getEpisodeMapping(simklIds.simklId, simklIds.type, onFailure)
            mapping.firstOrNull { it.tvdbSeason == season && it.tvdbEpisode == episode }
                ?.animeEpisode
                ?: episode
        } else episode

        val aniSkipDeferred = async {
            if (malId != null) fetchFromAniSkip(malId, animeEpisode, durationSec, aniSkipNeedsLength, onFailure) else emptyList()
        }
        val animeSkipDeferred = async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, animeEpisode, season = null, onFailure) else emptyList()
        }

        val introDbResult = introDbFirst
        val aniSkipResult = aniSkipDeferred.await()
        val animeSkipResult = animeSkipDeferred.await()
        return@coroutineScope mergeByPriority(introDbResult, aniSkipResult, animeSkipResult).also {
            InAppLogger.debug("Player/SkipIntro", "skip lookup result imdb=$imdbId s=$season e=$episode count=${it.size} introdb=${introDbResult.size} " +
                "aniskip=${aniSkipResult.size} animeskip=${animeSkipResult.size} complete=$complete")
            if (complete) cache[cacheKey] = it
        }
    }

    suspend fun getSkipIntervalsForMal(
        malId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
        durationSec: Int? = null,
        aniSkipNeedsLength: Boolean = false,
    ): List<SkipInterval> = coroutineScope {
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) return@coroutineScope emptyList()

        val cacheKey = "mal:$malId:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let { return@coroutineScope it }
        // A lookup with a failed request is not cached, so that it is tried again the next time.
        var complete = true
        val onFailure = { complete = false }

        val aniSkipDeferred = async { fetchFromAniSkip(malId, episode, durationSec, aniSkipNeedsLength, onFailure) }

        val simklIdsDeferred = async { SimklIdResolver.resolveIds("mal", malId, onFailure = onFailure) }
        val simklIds = simklIdsDeferred.await()
        // fork:player:skip-arm - ARM fills in what Simkl cannot map.
        val armImdb = if (imdbId == null && simklIds?.imdb == null) {
            armCall { SkipIntroApi.resolveMalToImdb(malId)?.imdb }
        } else null
        val resolvedImdbId = imdbId ?: simklIds?.imdb ?: armImdb

        val tvdbDeferred = async {
            if (introDbConfigured && resolvedImdbId != null && imdbSeason == null && simklIds != null) {
                SimklIdResolver.resolveEpisodeTvdb("mal", malId, episode, onFailure)
            } else null
        }

        // Anime-Skip only needs the AniList id, so it must not depend on the IntroDB episode mapping.
        val anilistId = simklIds?.anilist
            ?: armCall { SkipIntroApi.resolveMalToAnilist(malId)?.anilist?.toString() }
        val animeSkipDeferred = async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, episode, season = null, onFailure) else emptyList()
        }

        var introDb = emptyList<SkipInterval>()
        if (resolvedImdbId != null && introDbConfigured) {
            val tvdb = tvdbDeferred.await()
            val introDbSeason = imdbSeason ?: tvdb?.first
            if (introDbSeason != null) {
                val introDbEpisode = imdbEpisode ?: tvdb?.second ?: episode
                introDb = fetchFromIntroDb(resolvedImdbId, introDbSeason, introDbEpisode, onFailure)
            }
        }

        return@coroutineScope mergeByPriority(introDb, aniSkipDeferred.await(), animeSkipDeferred.await())
            .also {
                InAppLogger.debug("Player/SkipIntro", "skip lookup result key=$cacheKey count=${it.size} introdb=${introDb.size} complete=$complete")
                if (complete) cache[cacheKey] = it
            }
    }

    suspend fun getSkipIntervalsForKitsu(
        kitsuId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
        durationSec: Int? = null,
        aniSkipNeedsLength: Boolean = false,
    ): List<SkipInterval> = coroutineScope {
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) return@coroutineScope emptyList()

        val cacheKey = "kitsu:$kitsuId:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let { return@coroutineScope it }
        // A lookup with a failed request is not cached, so that it is tried again the next time.
        var complete = true
        val onFailure = { complete = false }

        val simklIdsDeferred = async { SimklIdResolver.resolveIds("kitsu", kitsuId, onFailure = onFailure) }
        val simklIds = simklIdsDeferred.await()
        // fork:player:skip-arm - ARM fills in what Simkl cannot map.
        val malIdStr = simklIds?.mal ?: armCall { SkipIntroApi.resolveKitsuToMal(kitsuId)?.myanimelist?.toString() }
        val resolvedImdbId = imdbId ?: simklIds?.imdb ?: armCall { SkipIntroApi.resolveKitsuToImdb(kitsuId)?.imdb }

        val aniSkipDeferred = async {
            if (malIdStr != null) fetchFromAniSkip(malIdStr, episode, durationSec, aniSkipNeedsLength, onFailure) else emptyList()
        }

        val tvdbDeferred = async {
            if (introDbConfigured && resolvedImdbId != null && imdbSeason == null && simklIds != null) {
                SimklIdResolver.resolveEpisodeTvdb("kitsu", kitsuId, episode, onFailure)
            } else null
        }

        // Anime-Skip only needs the AniList id, so it must not depend on the IntroDB episode mapping.
        val anilistId = simklIds?.anilist
            ?: armCall { SkipIntroApi.resolveKitsuToAnilist(kitsuId)?.anilist?.toString() }
        val animeSkipDeferred = async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, episode, season = null, onFailure) else emptyList()
        }

        var introDb = emptyList<SkipInterval>()
        if (resolvedImdbId != null && introDbConfigured) {
            val tvdb = tvdbDeferred.await()
            val introDbSeason = imdbSeason ?: tvdb?.first
            if (introDbSeason != null) {
                val introDbEpisode = imdbEpisode ?: tvdb?.second ?: episode
                introDb = fetchFromIntroDb(resolvedImdbId, introDbSeason, introDbEpisode, onFailure)
            }
        }

        return@coroutineScope mergeByPriority(introDb, aniSkipDeferred.await(), animeSkipDeferred.await())
            .also {
                InAppLogger.debug("Player/SkipIntro", "skip lookup result key=$cacheKey count=${it.size} introdb=${introDb.size} complete=$complete")
                if (complete) cache[cacheKey] = it
            }
    }

    private fun mergeByPriority(vararg providerResults: List<SkipInterval>): List<SkipInterval> {
        val chosen = LinkedHashMap<String, SkipInterval>()
        for (result in providerResults) {
            for (interval in result) {
                val category = segmentCategory(interval.type) ?: continue
                if (category !in chosen) chosen[category] = interval
            }
        }
        return chosen.values.toList()
    }

    private suspend fun fetchFromIntroDb(
        imdbId: String,
        season: Int,
        episode: Int,
        onFailure: () -> Unit,
    ): List<SkipInterval> =
        timed("IntroDB", INTRO_DB_TIMEOUT_MS, onFailure) { fetchFromIntroDbRaw(imdbId, season, episode, onFailure) }

    private suspend fun fetchFromIntroDbRaw(
        imdbId: String,
        season: Int,
        episode: Int,
        onFailure: () -> Unit,
    ): List<SkipInterval> {
        return try {
            val data = SkipIntroApi.getIntroDbSegments(imdbId, season, episode)
            if (data == null) {
                onFailure()
                return emptyList()
            }
            listOfNotNull(
                data.intro.toSkipIntervalOrNull("intro"),
                data.recap.toSkipIntervalOrNull("recap"),
                data.outro.toSkipIntervalOrNull("outro"),
            )
        } catch (_: Exception) {
            onFailure()
            emptyList()
        }
    }

    private fun IntroDbSegment?.toSkipIntervalOrNull(type: String): SkipInterval? {
        if (this == null) return null
        val start = startSec ?: startMs?.let { it / 1000.0 }
        val end = endSec ?: endMs?.let { it / 1000.0 }
        if (start == null || end == null || !start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
        return SkipInterval(startTime = start, endTime = end, type = type, provider = "introdb")
    }

    /**
     * AniSkip stores times per release cut. With [durationSec] only the cut matching the playing file is kept;
     * [needsLength] (the player's own lookups) answers nothing until the length is known. // fork:player:aniskip-length
     */
    private suspend fun fetchFromAniSkip(
        malId: String,
        episode: Int,
        durationSec: Int?,
        needsLength: Boolean,
        onFailure: () -> Unit,
    ): List<SkipInterval> =
        timed("AniSkip", ANISKIP_TIMEOUT_MS, onFailure) { fetchFromAniSkipRaw(malId, episode, durationSec, needsLength, onFailure) }

    private suspend fun fetchFromAniSkipRaw(
        malId: String,
        episode: Int,
        durationSec: Int?,
        needsLength: Boolean,
        onFailure: () -> Unit,
    ): List<SkipInterval> {
        val length = durationSec?.takeIf { it > 0 }
        if (needsLength && length == null) return emptyList()
        return try {
            val response = SkipIntroApi.getAniSkipTimes(malId, episode, length ?: 0)
            if (response == null) {
                onFailure()
                return emptyList()
            }
            if (length != null) response.toSkipIntervals(length) else response.toSkipIntervals()
        } catch (_: Exception) {
            onFailure()
            emptyList()
        }
    }

    private suspend fun fetchFromAnimeSkip(
        anilistId: String,
        episode: Int,
        season: Int?,
        onFailure: () -> Unit,
    ): List<SkipInterval> =
        timed("AnimeSkip", ANIME_SKIP_TIMEOUT_MS, onFailure) { fetchFromAnimeSkipRaw(anilistId, episode, season, onFailure) }

    private suspend fun fetchFromAnimeSkipRaw(
        anilistId: String,
        episode: Int,
        season: Int?,
        onFailure: () -> Unit,
    ): List<SkipInterval> {
        val settings = PlayerSettingsRepository.uiState.value
        val clientId = settings.animeSkipClientId.trim()
        if (clientId.isBlank()) return emptyList()
        if (!settings.animeSkipEnabled) return emptyList()

        return try {
            val showIds = resolveAnimeSkipShowIds(anilistId, clientId, onFailure)
            if (showIds.isEmpty()) return emptyList()

            for (showId in showIds) {
                val query = "{ findEpisodesByShowId(showId: \"$showId\") { season number baseDuration timestamps { at type { name } } } }"
                val episodes = SkipIntroApi.queryAnimeSkip(clientId, query)?.data?.findEpisodesByShowId
                if (episodes == null) {
                    onFailure()
                    continue
                }

                val result = episodes
                    .filter { ep ->
                        ep.number?.toIntOrNull() == episode &&
                            (season == null || ep.season?.toIntOrNull() == season)
                    }
                    .bestAnimeSkipIntervals()
                if (result.isNotEmpty()) return result
            }
            emptyList()
        } catch (_: Exception) {
            onFailure()
            emptyList()
        }
    }

    private suspend fun resolveAnimeSkipShowIds(
        anilistId: String,
        clientId: String,
        onFailure: () -> Unit,
    ): List<String> {
        animeSkipShowIdCache[anilistId]?.let { cached ->
            return if (cached == NO_ID) emptyList() else listOf(cached)
        }
        val query = "{ findShowsByExternalId(service: ANILIST, serviceId: \"$anilistId\") { id } }"
        val showIds = SkipIntroApi.queryAnimeSkip(clientId, query)?.data?.findShowsByExternalId?.map { it.id }
        if (showIds == null) {
            onFailure()
            return emptyList()
        }

        if (showIds.size == 1) animeSkipShowIdCache[anilistId] = showIds[0]
        else if (showIds.isEmpty()) animeSkipShowIdCache[anilistId] = NO_ID
        return showIds
    }

    suspend fun submitIntro(
        imdbId: String,
        season: Int,
        episode: Int,
        startSec: Double,
        endSec: Double,
        segmentType: String,
    ): Boolean {
        val settings = PlayerSettingsRepository.uiState.value
        val apiKey = settings.introDbApiKey.trim()
        if (!settings.introSubmitEnabled || apiKey.isBlank()) return false

        val request = SubmitIntroRequest(
            imdbId = imdbId,
            season = season,
            episode = episode,
            startSec = startSec,
            endSec = endSec,
            startMs = (startSec * 1000).toLong(),
            endMs = (endSec * 1000).toLong(),
            segmentType = segmentType,
        )

        return SkipIntroApi.submitIntro(apiKey, request)
    }

    suspend fun verifyIntroDbApiKey(apiKey: String): IntroDbKeyCheck {
        return SkipIntroApi.verifyIntroDbApiKey(apiKey)
    }

    fun clearCache() {
        cache.clear()
        animeSkipShowIdCache.clear()
        SimklIdResolver.clearCache()
    }
}

internal suspend fun resolveMovieSkipImdbId(
    contentId: String?,
    videoId: String?,
    resolveTmdb: suspend (Int) -> String?,
    resolveAnime: suspend (String, String) -> String?,
): String? {
    val ids = listOfNotNull(contentId, videoId).map(String::trim).distinct()
    val imdbPattern = Regex("tt[0-9]+")
    ids.map { it.substringBefore(':') }.firstOrNull { imdbPattern.matches(it) }?.let { return it }
    return ids.firstNotNullOfOrNull { id ->
        val parts = id.split(':')
        val value = parts.getOrNull(1)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return@firstNotNullOfOrNull null
        when (parts.first().lowercase()) {
            "tmdb" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { resolveTmdb(it) }
            "mal", "kitsu" -> resolveAnime(parts.first().lowercase(), value)
            else -> null
        }?.trim()?.takeIf { imdbPattern.matches(it) }
    }
}

/**
 * A show can hold several community entries for the same episode number, some of them incomplete.
 * Pick the entry covering the most segment categories (opening / ending / recap), then the one
 * with the most segments; on a tie the earlier entry wins.
 */
internal fun List<AnimeSkipEpisode>.bestAnimeSkipIntervals(): List<SkipInterval> =
    map { it.timestamps.orEmpty().toAnimeSkipIntervals(it.baseDuration) }
        .filter { it.isNotEmpty() }
        .maxWithOrNull(
            compareBy<List<SkipInterval>>(
                { intervals -> intervals.mapNotNull { segmentCategory(it.type) }.toSet().size },
                { it.size }
            )
        )
        .orEmpty()

/**
 * Anime-Skip timestamps only mark where a segment starts; each one ends where the next begins.
 * The last timestamp has no known end. Only an ending may run to the end of the episode, and only
 * when it starts in the second half of it (if the duration is known); an open-ended intro or recap
 * is dropped, since stretching it would skip the whole episode.
 */
internal fun List<AnimeSkipTimestamp>.toAnimeSkipIntervals(baseDuration: Double? = null): List<SkipInterval> {
    val sorted = sortedBy { it.at }
    return sorted.mapIndexedNotNull { i, ts ->
        val type = when (ts.type.name.lowercase()) {
            "intro", "new intro" -> "op"
            "credits", "new credits" -> "ed"
            "mixed intro" -> "mixed-op"
            "mixed credits" -> "mixed-ed"
            "recap" -> "recap"
            else -> return@mapIndexedNotNull null
        }
        val next = sorted.getOrNull(i + 1)
        val endTime = when {
            next != null -> next.at.takeIf { it > ts.at } ?: return@mapIndexedNotNull null
            segmentCategory(type) == "ending" && (baseDuration == null || ts.at >= baseDuration / 2) ->
                Double.MAX_VALUE
            else -> return@mapIndexedNotNull null
        }
        SkipInterval(startTime = ts.at, endTime = endTime, type = type, provider = "animeskip")
    }
}

internal fun segmentCategory(type: String): String? = when (type.lowercase()) {
    "intro", "op", "mixed-op" -> "opening"
    "outro", "ed", "mixed-ed", "credits", "ending" -> "ending"
    "recap" -> "recap"
    else -> null
}

/**
 * IntroDB is keyed by the IMDb (TVDB-style) season. ARM lists the OVA and special entries between
 * the seasons, so the entry's position is not the season number; use ARM's own season when present.
 */
internal fun List<ArmEntry>.imdbSeasonOf(malId: Int?): Int? {
    if (malId == null) return null
    val index = indexOfFirst { it.myanimelist == malId }
    if (index < 0) return null
    return get(index).thetvdbSeason ?: (index + 1)
}

/** A show's first episode has nothing to recap, so a recap segment there is bad data. */
internal fun List<SkipInterval>.withoutRecapOnFirstEpisode(season: Int?, episode: Int?): List<SkipInterval> =
    if (episode == 1 && (season == null || season <= 1)) {
        filterNot { segmentCategory(it.type) == "recap" }
    } else this

internal enum class SkipLabelKind { INTRO, CREDITS, RECAP, MOVIE_CREDITS, GENERIC }

/** Names the segment by its source type: op/mixed-op are the intro, ed/mixed-ed the credits. */
internal fun skipLabelKind(type: String?): SkipLabelKind = when (type?.trim()?.lowercase()) {
    "intro", "op", "mixed-op" -> SkipLabelKind.INTRO
    "outro", "ed", "mixed-ed", "credits", "ending" -> SkipLabelKind.CREDITS
    "recap" -> SkipLabelKind.RECAP
    "movie-credits" -> SkipLabelKind.MOVIE_CREDITS
    else -> SkipLabelKind.GENERIC
}

internal fun IntroDbSegmentsResponse.toSkipIntervals(): List<SkipInterval> = listOfNotNull(
    intro.toSkipIntervalOrNull("intro"),
    recap.toSkipIntervalOrNull("recap"),
    outro.toSkipIntervalOrNull("outro"),
)

private fun IntroDbSegment?.toSkipIntervalOrNull(type: String): SkipInterval? {
    if (this == null) return null
    val start = startSec ?: startMs?.let { it / 1000.0 }
    val end = endSec ?: endMs?.let { it / 1000.0 }
    if (start == null || end == null || !start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
    return SkipInterval(startTime = start, endTime = end, type = type, provider = "introdb")
}

internal fun AniSkipResponse.toSkipIntervals(): List<SkipInterval> = toSkipIntervals { true }

internal const val ANISKIP_LENGTH_TOLERANCE_SEC = 15.0

/** Keeps only the results timed against a cut within [ANISKIP_LENGTH_TOLERANCE_SEC] of the playing file. */
internal fun AniSkipResponse.toSkipIntervals(durationSec: Int): List<SkipInterval> =
    toSkipIntervals { abs(it.episodeLength - durationSec) <= ANISKIP_LENGTH_TOLERANCE_SEC }

private fun AniSkipResponse.toSkipIntervals(keep: (AniSkipResult) -> Boolean): List<SkipInterval> =
    if (!found) emptyList() else results.orEmpty().filter(keep).map { result ->
        SkipInterval(
            startTime = result.interval.startTime,
            endTime = result.interval.endTime,
            type = result.skipType,
            provider = "aniskip",
        )
    }

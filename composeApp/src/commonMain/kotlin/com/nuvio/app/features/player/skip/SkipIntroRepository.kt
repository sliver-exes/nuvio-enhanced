package com.nuvio.app.features.player.skip

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.player.PlayerSettingsRepository
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

object SkipIntroRepository {

    /** Set when a provider call timed out or failed, so a partial result is not cached as final. */
    private class LookupHealth {
        var failed = false
    }

    private val cache = SynchronizedCache<String, List<SkipInterval>>()
    private val imdbEntriesCache = SynchronizedCache<String, List<ArmEntry>>()
    private val animeSkipShowIdCache = SynchronizedCache<String, String>()
    private const val NO_ID = "__none__"
    private const val INTRO_DB_TIMEOUT_MS = 5_000L
    private const val ARM_LOOKUP_TIMEOUT_MS = 3_000L
    private const val ANISKIP_TIMEOUT_MS = 3_000L
    private const val ANIME_SKIP_TIMEOUT_MS = 3_000L
    private const val ANIME_SKIP_SHOW_LOOKUP_TIMEOUT_MS = 3_000L

    private val introDbConfigured: Boolean
        get() = IntroDbConfig.URL.isNotBlank()

    /** Resolves episode intervals from the video id scheme (IMDb, MAL or Kitsu). */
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
        )
        videoId.startsWith("kitsu:") -> getSkipIntervalsForKitsu(
            kitsuId = videoId.removePrefix("kitsu:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
            durationSec = durationSec,
        )
        else -> getSkipIntervals(
            // Other id schemes (tmdb:, an addon's own) fall back to the title's IMDb id.
            imdbId = videoId.substringBefore(':').takeIf { it.startsWith("tt") }
                ?: imdbFromContent?.substringBefore(':')?.takeIf { it.startsWith("tt") },
            season = season,
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            durationSec = durationSec,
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
    ): List<SkipInterval> = coroutineScope {
        if (imdbId == null) {
            InAppLogger.debug("Player/SkipIntro", "skip lookup ignored: imdbId missing s=$season e=$episode")
            return@coroutineScope emptyList()
        }
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) {
            InAppLogger.debug("Player/SkipIntro", "skip lookup disabled imdb=$imdbId s=$season e=$episode")
            return@coroutineScope emptyList()
        }

        val cacheKey = "$imdbId:$season:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let { cached ->
            InAppLogger.debug("Player/SkipIntro", "skip lookup cache hit imdb=$imdbId s=$season e=$episode count=${cached.size}")
            return@coroutineScope cached
        }
        InAppLogger.info(
            "Player/SkipIntro",
            "skip lookup imdb=$imdbId s=$season e=$episode introDb=$introDbConfigured " +
                "animeSkip=${settings.animeSkipEnabled}",
        )

        val health = LookupHealth()
        val introDbDeferred = async {
            if (introDbConfigured) fetchFromIntroDb(imdbId, season, episode, health) else emptyList()
        }
        // Resolve IMDB -> season-specific MAL/AniList via Simkl full_anime_seasons.
        // Kept as a deferred so it runs alongside IntroDB: the fork returns early when IntroDB
        // already has an opening, and cancels this lookup instead of waiting for it.
        val simklIdsDeferred = async { SimklIdResolver.resolveIdsForImdbEpisode(imdbId, season, episode) }

        val introDb = introDbDeferred.await()
        if (introDb.hasOpeningSegment()) {
            simklIdsDeferred.cancel()
            InAppLogger.info(
                "Player/SkipIntro",
                "skip lookup fast result imdb=$imdbId s=$season e=$episode count=${introDb.size} provider=introdb",
            )
            if (!health.failed) cache[cacheKey] = introDb
            return@coroutineScope introDb
        }

        val simklIds = simklIdsDeferred.await()
        // Simkl sometimes has no MAL id (or files the title as a show); ARM maps IMDb to MAL by season.
        val armMalId = if (simklIds?.mal == null) {
            val entries = resolveImdbEntries(imdbId, health)
            (entries.firstOrNull { it.thetvdbSeason == season && it.thetvdbSeason != 0 }
                ?: entries.getOrNull(season - 1) ?: entries.singleOrNull())?.myanimelist?.toString()
        } else {
            null
        }
        val malId = simklIds?.mal ?: armMalId
        val anilistId = simklIds?.anilist

        // Remap the TVDB episode number to the anime-entry-local episode number.
        val animeEpisode = if (simklIds != null) {
            val mapping = SimklIdResolver.getEpisodeMapping(simklIds.simklId, simklIds.type)
            mapping.firstOrNull { it.tvdbSeason == season && it.tvdbEpisode == episode }
                ?.animeEpisode
                ?: episode
        } else episode

        val aniSkipDeferred = async {
            if (malId != null) fetchFromAniSkip(malId, animeEpisode, durationSec, health) else emptyList()
        }
        val animeSkipDeferred = async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, animeEpisode, season = null, health = health) else emptyList()
        }

        val animeSkip = animeSkipDeferred.await()
        val aniSkip = aniSkipDeferred.await()
        return@coroutineScope mergeByPriority(
            introDb,
            aniSkip,
            animeSkip,
        ).also { merged ->
            InAppLogger.info(
                "Player/SkipIntro",
                "skip lookup result imdb=$imdbId s=$season e=$episode count=${merged.size} " +
                    "introdb=${introDb.size} animeskip=${animeSkip.size} aniskip=${aniSkip.size}",
            )
            if (!health.failed) cache[cacheKey] = merged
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
    ): List<SkipInterval> = coroutineScope {
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) {
            InAppLogger.debug("Player/SkipIntro", "skip lookup disabled mal=$malId e=$episode")
            return@coroutineScope emptyList()
        }

        val cacheKey = "mal:$malId:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let { cached ->
            InAppLogger.debug("Player/SkipIntro", "skip lookup cache hit mal=$malId e=$episode count=${cached.size}")
            return@coroutineScope cached
        }
        InAppLogger.info("Player/SkipIntro", "skip lookup mal=$malId e=$episode")

        val health = LookupHealth()
        val aniSkipDeferred = async { fetchFromAniSkip(malId, episode, durationSec, health) }

        val imdbIdDeferred = async {
            try {
                SkipIntroApi.resolveMalToImdb(malId)?.imdb
            } catch (_: Exception) { health.failed = true; null }
        }

        var introDb = emptyList<SkipInterval>()
        var animeSkip = emptyList<SkipInterval>()
        val imdbId = imdbIdDeferred.await()
        if (imdbId != null) {
            val entries = resolveImdbEntries(imdbId, health)
            // The played entry is missing from ARM's list: use the season the caller knows, never guess one.
            val season = entries.imdbSeasonOf(malId.toIntOrNull()) ?: imdbSeason?.takeIf { it > 0 }
            if (season != null) {
                val introDbDeferred = async {
                    if (introDbConfigured) fetchFromIntroDb(imdbId, season, episode, health) else emptyList()
                }
                val animeSkipDeferred = async { fetchAnimeSkipForEntries(entries, season, episode, health) }
                introDb = introDbDeferred.await()
                animeSkip = animeSkipDeferred.await()
            } else {
                InAppLogger.debug("Player/SkipIntro", "season unresolved mal=$malId imdb=$imdbId, IntroDB and Anime-Skip entries skipped")
            }
        } else {
            val anilistId = try {
                SkipIntroApi.resolveMalToAnilist(malId)?.anilist?.toString()
            } catch (_: Exception) { health.failed = true; null }
            if (anilistId != null) animeSkip = fetchFromAnimeSkip(anilistId, episode, season = null, health = health)
        }

        val aniSkip = aniSkipDeferred.await()
        // AniSkip is keyed by the exact MAL entry and episode; IntroDB is reached through an inferred
        // season, so on a disagreement the AniSkip segment wins.
        return@coroutineScope mergeByPriority(aniSkip, introDb, animeSkip).also { merged ->
            InAppLogger.info(
                "Player/SkipIntro",
                "skip lookup result mal=$malId e=$episode count=${merged.size} " +
                    "introdb=${introDb.size} animeskip=${animeSkip.size} aniskip=${aniSkip.size}",
            )
            if (!health.failed) cache[cacheKey] = merged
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
    ): List<SkipInterval> = coroutineScope {
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) {
            InAppLogger.debug("Player/SkipIntro", "skip lookup disabled kitsu=$kitsuId e=$episode")
            return@coroutineScope emptyList()
        }

        val cacheKey = "kitsu:$kitsuId:$episode:d${durationSec ?: 0}"
        cache[cacheKey]?.let { cached ->
            InAppLogger.debug("Player/SkipIntro", "skip lookup cache hit kitsu=$kitsuId e=$episode count=${cached.size}")
            return@coroutineScope cached
        }
        InAppLogger.info("Player/SkipIntro", "skip lookup kitsu=$kitsuId e=$episode")

        val health = LookupHealth()
        val malIdDeferred = async {
            try {
                SkipIntroApi.resolveKitsuToMal(kitsuId)?.myanimelist?.toString()
            } catch (_: Exception) { health.failed = true; null }
        }
        val imdbIdDeferred = async {
            try {
                SkipIntroApi.resolveKitsuToImdb(kitsuId)?.imdb
            } catch (_: Exception) { health.failed = true; null }
        }
        val aniSkipDeferred = async {
            malIdDeferred.await()?.let { fetchFromAniSkip(it, episode, durationSec, health) } ?: emptyList()
        }

        var introDb = emptyList<SkipInterval>()
        var animeSkip = emptyList<SkipInterval>()
        val imdbId = imdbIdDeferred.await()
        if (imdbId != null) {
            val entries = resolveImdbEntries(imdbId, health)
            // The played entry is missing from ARM's list: use the season the caller knows, never guess one.
            val season = entries.indexOfFirst { it.kitsu == kitsuId.toIntOrNull() }
                .takeIf { it >= 0 }?.let { it + 1 }
                ?: imdbSeason?.takeIf { it > 0 }
            if (season != null) {
                val introDbDeferred = async {
                    if (introDbConfigured) fetchFromIntroDb(imdbId, season, episode, health) else emptyList()
                }
                val animeSkipDeferred = async { fetchAnimeSkipForEntries(entries, season, episode, health) }
                introDb = introDbDeferred.await()
                animeSkip = animeSkipDeferred.await()
            } else {
                InAppLogger.debug("Player/SkipIntro", "season unresolved kitsu=$kitsuId imdb=$imdbId, IntroDB and Anime-Skip entries skipped")
            }
        } else {
            val anilistId = try {
                SkipIntroApi.resolveKitsuToAnilist(kitsuId)?.anilist?.toString()
            } catch (_: Exception) { health.failed = true; null }
            if (anilistId != null) animeSkip = fetchFromAnimeSkip(anilistId, episode, season = null, health = health)
        }

        val aniSkip = aniSkipDeferred.await()
        return@coroutineScope mergeByPriority(introDb, aniSkip, animeSkip).also { merged ->
            InAppLogger.info(
                "Player/SkipIntro",
                "skip lookup result kitsu=$kitsuId e=$episode count=${merged.size} " +
                    "introdb=${introDb.size} animeskip=${animeSkip.size} aniskip=${aniSkip.size}",
            )
            if (!health.failed) cache[cacheKey] = merged
        }
    }

    /**
     * Merge provider results into one best-of: fill each segment category (opening / ending /
     * recap) from the highest-priority provider that has it. Arguments MUST be passed in priority
     * order (IntroDB has the broadest coverage, then Anime-Skip, then AniSkip), so a partial
     * result from one provider never shadows a complete segment from another.
     */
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

    private fun List<SkipInterval>.hasOpeningSegment(): Boolean = any { interval ->
        segmentCategory(interval.type) == "opening"
    }

    private suspend fun <T> withSkipProviderTimeout(
        provider: String,
        timeoutMs: Long,
        fallback: T,
        health: LookupHealth? = null,
        block: suspend () -> T,
    ): T {
        val result = withTimeoutOrNull(timeoutMs) { block() }
        if (result == null) {
            health?.failed = true
            InAppLogger.warn("Player/SkipIntro", "$provider timed out after ${timeoutMs}ms")
            return fallback
        }
        return result
    }

    // AnimeSkip: season-specific AniList ID first, then season-1 as a season-filtered fallback.
    private suspend fun fetchAnimeSkipForEntries(
        entries: List<ArmEntry>,
        season: Int,
        episode: Int,
        health: LookupHealth? = null,
    ): List<SkipInterval> {
        val seasonAnilistId = entries.getOrNull(season - 1)?.anilist?.toString()
        val fallbackAnilistId = entries.firstOrNull()?.anilist?.toString()
        for ((anilistId, seasonFilter) in listOfNotNull(
            seasonAnilistId?.let { it to null },
            if (fallbackAnilistId != null && fallbackAnilistId != seasonAnilistId) fallbackAnilistId to season else null
        )) {
            val result = fetchFromAnimeSkip(anilistId, episode, season = seasonFilter, health = health)
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }
    private suspend fun fetchFromIntroDb(
        imdbId: String,
        season: Int,
        episode: Int,
        health: LookupHealth? = null,
    ): List<SkipInterval> {
        return withSkipProviderTimeout("IntroDB", INTRO_DB_TIMEOUT_MS, emptyList(), health) {
            try {
                InAppLogger.debug("Player/SkipIntro", "IntroDB fetch imdb=$imdbId s=$season e=$episode")
                val data = SkipIntroApi.getIntroDbSegments(imdbId, season, episode)
                if (data == null) {
                    InAppLogger.debug("Player/SkipIntro", "IntroDB empty imdb=$imdbId s=$season e=$episode")
                    emptyList()
                } else {
                    data.toSkipIntervals().also { result ->
                        InAppLogger.debug("Player/SkipIntro", "IntroDB result imdb=$imdbId s=$season e=$episode count=${result.size}")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                health?.failed = true
                InAppLogger.warn(
                    "Player/SkipIntro",
                    "IntroDB failed imdb=$imdbId s=$season e=$episode error=${InAppLogger.throwableSummary(error)}",
                )
                emptyList()
            }
        }
    }

    private suspend fun fetchFromAniSkip(
        malId: String,
        episode: Int,
        durationSec: Int?,
        health: LookupHealth? = null,
    ): List<SkipInterval> {
        // AniSkip stores times per release cut; without the file's length we can't pick the right one.
        if (durationSec == null || durationSec <= 0) return emptyList()
        return withSkipProviderTimeout("AniSkip", ANISKIP_TIMEOUT_MS, emptyList(), health) {
            try {
                InAppLogger.debug("Player/SkipIntro", "AniSkip fetch mal=$malId e=$episode")
                val response = SkipIntroApi.getAniSkipTimes(malId, episode, durationSec)
                when {
                    response == null -> {
                        InAppLogger.debug("Player/SkipIntro", "AniSkip empty mal=$malId e=$episode")
                        emptyList()
                    }
                    !response.found -> {
                        InAppLogger.debug("Player/SkipIntro", "AniSkip not found mal=$malId e=$episode")
                        emptyList()
                    }
                    else -> {
                        response.toSkipIntervals(durationSec).also { result ->
                            InAppLogger.debug("Player/SkipIntro", "AniSkip result mal=$malId e=$episode count=${result.size}")
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                health?.failed = true
                InAppLogger.warn(
                    "Player/SkipIntro",
                    "AniSkip failed mal=$malId e=$episode error=${InAppLogger.throwableSummary(error)}",
                )
                emptyList()
            }
        }
    }

    private suspend fun fetchFromAnimeSkip(
        anilistId: String,
        episode: Int,
        season: Int?,
        health: LookupHealth? = null,
    ): List<SkipInterval> {
        val settings = PlayerSettingsRepository.uiState.value
        val clientId = settings.animeSkipClientId.trim()
        if (clientId.isBlank()) {
            InAppLogger.debug("Player/SkipIntro", "AnimeSkip skipped: client id missing anilist=$anilistId e=$episode")
            return emptyList()
        }
        if (!settings.animeSkipEnabled) {
            InAppLogger.debug("Player/SkipIntro", "AnimeSkip disabled anilist=$anilistId e=$episode")
            return emptyList()
        }

        return withSkipProviderTimeout("AnimeSkip", ANIME_SKIP_TIMEOUT_MS, emptyList(), health) {
            try {
                InAppLogger.debug("Player/SkipIntro", "AnimeSkip fetch anilist=$anilistId e=$episode season=${season ?: 0}")
                val showIds = resolveAnimeSkipShowIds(anilistId, clientId, health)
                if (showIds.isEmpty()) {
                    InAppLogger.debug("Player/SkipIntro", "AnimeSkip show id not found anilist=$anilistId")
                    return@withSkipProviderTimeout emptyList()
                }

                for (showId in showIds) {
                    val query = "{ findEpisodesByShowId(showId: \"$showId\") { season number baseDuration timestamps { at type { name } } } }"
                    val response = SkipIntroApi.queryAnimeSkip(clientId, query) ?: continue
                    val episodes = response.data?.findEpisodesByShowId ?: continue

                    val result = episodes
                        .filter { ep ->
                            ep.number?.toIntOrNull() == episode &&
                                (season == null || ep.season?.toIntOrNull() == season)
                        }
                        .bestAnimeSkipIntervals()
                    if (result.isNotEmpty()) {
                        InAppLogger.debug(
                            "Player/SkipIntro",
                            "AnimeSkip result anilist=$anilistId showId=$showId e=$episode count=${result.size}",
                        )
                        return@withSkipProviderTimeout result
                    }
                }
                InAppLogger.debug("Player/SkipIntro", "AnimeSkip empty anilist=$anilistId e=$episode")
                emptyList()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                health?.failed = true
                InAppLogger.warn(
                    "Player/SkipIntro",
                    "AnimeSkip failed anilist=$anilistId e=$episode error=${InAppLogger.throwableSummary(error)}",
                )
                emptyList()
            }
        }
    }

    private suspend fun resolveAnimeSkipShowIds(
        anilistId: String,
        clientId: String,
        health: LookupHealth? = null,
    ): List<String> {
        animeSkipShowIdCache[anilistId]?.let { cached ->
            InAppLogger.debug("Player/SkipIntro", "AnimeSkip show id cache hit anilist=$anilistId value=$cached")
            return if (cached == NO_ID) emptyList() else listOf(cached)
        }
        val query = "{ findShowsByExternalId(service: ANILIST, serviceId: \"$anilistId\") { id } }"
        val lookupHealth = LookupHealth()
        val showIds = withSkipProviderTimeout(
            provider = "AnimeSkip show resolve",
            timeoutMs = ANIME_SKIP_SHOW_LOOKUP_TIMEOUT_MS,
            fallback = emptyList(),
            health = lookupHealth,
        ) {
            try {
                SkipIntroApi.queryAnimeSkip(clientId, query)
                    ?.data?.findShowsByExternalId?.map { it.id } ?: emptyList()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lookupHealth.failed = true
                InAppLogger.warn(
                    "Player/SkipIntro",
                    "AnimeSkip show id resolve failed anilist=$anilistId error=${InAppLogger.throwableSummary(error)}",
                )
                emptyList()
            }
        }
        // A timeout or error also returns an empty list; only a finished query may be cached as "no show".
        if (lookupHealth.failed) health?.failed = true

        if (!lookupHealth.failed) {
            if (showIds.size == 1) animeSkipShowIdCache[anilistId] = showIds[0]
            else if (showIds.isEmpty()) animeSkipShowIdCache[anilistId] = NO_ID
        }
        return showIds
    }

    private suspend fun resolveImdbEntries(imdbId: String, health: LookupHealth? = null): List<ArmEntry> {
        imdbEntriesCache[imdbId]?.let { cached ->
            InAppLogger.debug("Player/SkipIntro", "ARM cache hit imdb=$imdbId entries=${cached.size}")
            return cached
        }
        val lookupHealth = LookupHealth()
        val entries = withSkipProviderTimeout("ARM resolve", ARM_LOOKUP_TIMEOUT_MS, emptyList(), lookupHealth) {
            try {
                SkipIntroApi.resolveImdbToAll(imdbId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lookupHealth.failed = true
                InAppLogger.warn("Player/SkipIntro", "ARM resolve failed imdb=$imdbId error=${InAppLogger.throwableSummary(error)}")
                emptyList()
            }
        }
        InAppLogger.debug("Player/SkipIntro", "ARM resolve imdb=$imdbId entries=${entries.size}")
        if (lookupHealth.failed) {
            health?.failed = true
        } else {
            imdbEntriesCache[imdbId] = entries
        }
        return entries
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
        if (!settings.introSubmitEnabled || apiKey.isBlank()) {
            InAppLogger.warn(
                "Player/SkipIntro",
                "submit skipped imdb=$imdbId s=$season e=$episode enabled=${settings.introSubmitEnabled} apiKey=${apiKey.isNotBlank()}",
            )
            return false
        }

        InAppLogger.info(
            "Player/SkipIntro",
            "submit requested imdb=$imdbId s=$season e=$episode type=$segmentType start=$startSec end=$endSec",
        )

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

        return try {
            SkipIntroApi.submitIntro(apiKey, request).also { success ->
                InAppLogger.info(
                    "Player/SkipIntro",
                    "submit result imdb=$imdbId s=$season e=$episode type=$segmentType success=$success",
                )
            }
        } catch (error: Exception) {
            InAppLogger.warn(
                "Player/SkipIntro",
                "submit failed imdb=$imdbId s=$season e=$episode type=$segmentType " +
                    "error=${InAppLogger.throwableSummary(error)}",
            )
            throw error
        }
    }

    suspend fun verifyIntroDbApiKey(apiKey: String): IntroDbKeyCheck {
        InAppLogger.debug("Player/SkipIntro", "verify IntroDB api key requested hasKey=${apiKey.isNotBlank()}")
        return try {
            SkipIntroApi.verifyIntroDbApiKey(apiKey).also { success ->
                InAppLogger.info("Player/SkipIntro", "verify IntroDB api key result=$success")
            }
        } catch (error: Exception) {
            InAppLogger.warn("Player/SkipIntro", "verify IntroDB api key failed error=${InAppLogger.throwableSummary(error)}")
            throw error
        }
    }

    fun clearCache() {
        cache.clear()
        imdbEntriesCache.clear()
        animeSkipShowIdCache.clear()
        InAppLogger.info("Player/SkipIntro", "skip caches cleared")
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

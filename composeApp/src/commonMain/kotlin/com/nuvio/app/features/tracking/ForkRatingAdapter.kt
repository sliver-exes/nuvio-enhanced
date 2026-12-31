package com.nuvio.app.features.tracking

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Plugs a fork [ForkRatingBackend] (AniList, WeTrakr, PublicMetaDB) into upstream's
 * [TrackingRatings] as a plain [TrackingRatingProvider]. Records are cached per profile and
 * refreshed on enable and after every write, so [rating] stays a synchronous read.
 */
internal class ForkRatingAdapter(private val backend: ForkRatingBackend) : TrackingRatingProvider {
    private val log = Logger.withTag("ForkRatingAdapter")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loadMutex = Mutex()
    private val records = MutableStateFlow<Pair<Int, List<TrackingRatingRecord>>?>(null)
    private val loading = MutableStateFlow(false)

    override val providerId: TrackingProviderId get() = backend.providerId
    override val changes: Flow<Any?> get() = records
    override val supportsSeasonRatings: Boolean get() = TrackingRatingScope.SEASON in backend.supportedScopes

    override fun supports(media: TrackingMediaReference): Boolean =
        media.toRatingTarget()?.let(backend::canRate) == true

    override fun rating(media: TrackingMediaReference): Double? {
        val profileId = ProfileRepository.activeProfileId
        val current = records.value
        if (current == null || current.first != profileId) {
            reload(profileId)
            return null
        }
        val target = media.toRatingTarget() ?: return null
        return current.second.firstOrNull { it.matches(target) }?.rating?.toDouble()
    }

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
        val raw = media.toRatingTarget() ?: return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        return try {
            val target = backend.normalize(raw)
            if (rating == null) backend.removeRating(profileId, target) else backend.setRating(profileId, target, rating)
            loadNow(profileId)
            TrackingMutationResult(attemptedCount = 1)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "${backend.providerId} rating failed: ${error.message}" }
            TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        }
    }

    override fun onEnabled() {
        reload(ProfileRepository.activeProfileId)
    }

    private fun reload(profileId: Int) {
        if (!loading.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                loadNow(profileId)
            } finally {
                loading.value = false
            }
        }
    }

    private suspend fun loadNow(profileId: Int) = loadMutex.withLock {
        try {
            val fetched = backend.supportedScopes.flatMap { backend.fetchRatings(profileId, it) }
            records.update { fetched.let { profileId to it } }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "${backend.providerId} ratings fetch failed: ${error.message}" }
        }
    }
}

internal fun TrackingMediaReference.toRatingTarget(): TrackingRatingTarget? {
    val ep = episode
    val ratedSeason = ratingSeason
    return when {
        ratedSeason != null && ep == null && kind != TrackingMediaKind.MOVIE -> TrackingRatingTarget(
            scope = TrackingRatingScope.SEASON,
            kind = kind,
            ids = ids,
            title = title,
            year = year,
            season = ratedSeason,
            catalog = catalog,
        )
        ep != null -> {
            val season = ep.season ?: return null
            TrackingRatingTarget(
                scope = TrackingRatingScope.EPISODE,
                kind = kind,
                ids = ids,
                title = title,
                year = year,
                season = season,
                episode = ep.number,
                episodeTitle = ep.title,
                catalog = catalog,
            )
        }
        kind == TrackingMediaKind.MOVIE -> TrackingRatingTarget(TrackingRatingScope.MOVIE, kind, ids, title, year, catalog = catalog)
        else -> TrackingRatingTarget(TrackingRatingScope.SHOW, kind, ids, title, year, catalog = catalog)
    }
}

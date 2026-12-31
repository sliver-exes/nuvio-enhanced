package com.nuvio.app.features.trakt

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal class TraktSyncEngine(
    private val remote: TraktSyncRemote,
    private val nowEpochMs: () -> Long,
) {
    /** The failure of a part that was skipped in the last pass (fork:trakt:partial-failure); the repository shows it. */
    @kotlin.concurrent.Volatile
    var partialFailure: Throwable? = null
        private set

    suspend fun synchronize(current: TraktSyncSnapshot): TraktSyncSnapshot = coroutineScope {
        partialFailure = null
        val activities = remote.fetchActivities()
        val previous = current.activities
        if (!current.isInitialized || previous == null || current.schemaVersion < TRAKT_SNAPSHOT_SCHEMA_VERSION) {
            return@coroutineScope initialSync(activities)
        }
        if (activities.all != null && activities.all == previous.all && current.ratings != null) {
            return@coroutineScope current.copy(activities = activities, lastCheckedAtEpochMs = nowEpochMs())
        }

        val moviesChanged = activities.moviesWatchedAt != previous.moviesWatchedAt
        val episodesChanged = activities.episodesWatchedAt != previous.episodesWatchedAt
        val playbackChanged = moviesChanged ||
            episodesChanged ||
            activities.moviesPausedAt != previous.moviesPausedAt ||
            activities.episodesPausedAt != previous.episodesPausedAt
        val droppedChanged = activities.showsDroppedAt != previous.showsDroppedAt ||
            activities.showsHiddenAt != previous.showsHiddenAt
        val ratingsChanged = current.ratings == null ||
            activities.moviesRatedAt != previous.moviesRatedAt ||
            activities.showsRatedAt != previous.showsRatedAt ||
            activities.episodesRatedAt != previous.episodesRatedAt

        // fork:trakt:partial-failure - one failing endpoint keeps its previous data and is retried on the
        // next pass; the others still update. Only a pass where everything that was asked for failed throws.
        suspend fun <T> kotlinx.coroutines.CoroutineScope.part(changed: Boolean, keep: T, fetch: suspend () -> T) =
            async {
                if (!changed) return@async Result.success(keep) to false
                try {
                    Result.success(fetch()) to true
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure<T>(error) to true
                }
            }
        val watchedMovies = part(moviesChanged, current.watchedMovies) { remote.fetchWatchedMovies() }
        val watchedShows = part(episodesChanged, current.watchedShows) { remote.fetchWatchedShows() }
        val playback = part(playbackChanged, current.playback) { remote.fetchPlayback() }
        val droppedShows = part(droppedChanged, current.droppedShows) { remote.fetchDroppedShows() }
        val ratings = part(ratingsChanged, current.ratings) { remote.fetchRatings() }
        val movies = watchedMovies.await()
        val shows = watchedShows.await()
        val playbackResult = playback.await()
        val dropped = droppedShows.await()
        val ratingsResult = ratings.await()
        val attempted = listOf(movies, shows, playbackResult, dropped, ratingsResult).filter { it.second }
        if (attempted.isNotEmpty() && attempted.all { it.first.isFailure }) throw attempted.first().first.exceptionOrNull()!!
        partialFailure = attempted.firstNotNullOfOrNull { it.first.exceptionOrNull() }
        // A failed part leaves its activity stamps unset, so the next pass sees it as changed again.
        var stamped = activities
        if (movies.first.isFailure) stamped = stamped.copy(moviesWatchedAt = null)
        if (shows.first.isFailure) stamped = stamped.copy(episodesWatchedAt = null)
        if (playbackResult.first.isFailure) stamped = stamped.copy(moviesPausedAt = null, episodesPausedAt = null)
        if (dropped.first.isFailure) stamped = stamped.copy(showsDroppedAt = null, showsHiddenAt = null)
        if (ratingsResult.first.isFailure) stamped = stamped.copy(moviesRatedAt = null, showsRatedAt = null, episodesRatedAt = null)
        if (stamped != activities) stamped = stamped.copy(all = null)
        val updated = current.copy(
            activities = stamped,
            watchedMovies = movies.first.getOrDefault(current.watchedMovies),
            watchedShows = shows.first.getOrDefault(current.watchedShows),
            playback = playbackResult.first.getOrDefault(current.playback),
            droppedShows = dropped.first.getOrDefault(current.droppedShows),
            ratings = ratingsResult.first.getOrDefault(current.ratings),
        )
        val now = nowEpochMs()
        updated.copy(lastSyncedAtEpochMs = now, lastCheckedAtEpochMs = now)
    }

    private suspend fun initialSync(activities: TraktSyncActivities): TraktSyncSnapshot = coroutineScope {
        val watchedMovies = async { remote.fetchWatchedMovies() }
        val watchedShows = async { remote.fetchWatchedShows() }
        val playback = async { remote.fetchPlayback() }
        val droppedShows = async { remote.fetchDroppedShows() }
        val ratings = async { remote.fetchRatings() }
        val fetchedMovies = watchedMovies.await()
        val fetchedShows = watchedShows.await()
        val fetchedPlayback = playback.await()
        val fetchedDropped = droppedShows.await()
        val fetchedRatings = ratings.await()
        val now = nowEpochMs()
        TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            activities = activities,
            watchedMovies = fetchedMovies,
            watchedShows = fetchedShows,
            playback = fetchedPlayback,
            droppedShows = fetchedDropped,
            ratings = fetchedRatings,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now,
        )
    }
}

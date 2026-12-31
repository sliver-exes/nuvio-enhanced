package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class TraktStopOutcome { DELIVERED, RETRY_LATER, DROP }

/** 2xx and 409 (already scrobbled) are done; a rate limit or server error is worth replaying; other 4xx never will succeed. */
internal fun traktStopOutcome(status: Int): TraktStopOutcome = when {
    status in 200..299 || status == 409 -> TraktStopOutcome.DELIVERED
    isTransientTraktWatchedStatus(status) -> TraktStopOutcome.RETRY_LATER
    else -> TraktStopOutcome.DROP
}

/** Wait before the next scrobble attempt after a transient [status]; honours Retry-After on a 429. */
internal fun traktScrobbleRetryDelayMs(
    status: Int,
    attempt: Int,
    retryAfter: String?,
    retryDelayMs: Long,
    serverOverloadedDelayMs: Long,
): Long = when {
    status == 429 -> traktWatchedRetryDelayMs(attempt - 1, retryAfter)
    status in 502..504 -> serverOverloadedDelayMs
    else -> retryDelayMs * attempt
}

/**
 * Durable offline/429 queue for the Trakt writes upstream gives up on: scrobble stops and Continue
 * Watching removals. Entries are kept in [TraktPendingSync] and replayed after the next sync refresh.
 */
internal object TraktPendingQueue {
    private val log = Logger.withTag("TraktPendingQueue")
    private val stopReplayMutex = Mutex()
    private val replaying = atomic(false)

    suspend fun queueStop(profileId: Int, itemKey: String, body: String) {
        TraktPendingSync.update { state ->
            state.withStop(
                TraktPendingStop(profileId, itemKey, body, TraktPlatformClock.nowEpochMs()),
            )
        }
        log.w { "Queued Trakt stop for $itemKey; it is replayed on the next sync refresh" }
    }

    /** A delivered stop supersedes an older queued one for the same title. */
    suspend fun supersedeStop(profileId: Int, itemKey: String) {
        TraktPendingSync.update { state ->
            state.copy(stops = state.stops.filterNot { it.profileId == profileId && it.itemKey == itemKey })
        }
    }

    suspend fun queueRemoval(contentId: String, season: Int?, episode: Int?) {
        TraktPendingSync.update { state ->
            state.withRemoval(TraktPendingRemoval(contentId, season, episode, TraktPlatformClock.nowEpochMs()))
        }
        log.w { "Queued Trakt playback removal for $contentId; it is retried on the next sync refresh" }
    }

    suspend fun clearRemoval(contentId: String, season: Int?, episode: Int?) {
        TraktPendingSync.update { state ->
            state.copy(
                removals = state.removals.filterNot {
                    it.contentId == contentId && it.season == season && it.episode == episode
                },
            )
        }
    }

    /** Replays queued stops, then queued removals. Re-entrant calls (a removal refreshes) are ignored. */
    suspend fun replay(profileId: Int) {
        if (!replaying.compareAndSet(expect = false, update = true)) return
        try {
            if (TraktPendingSync.snapshot().isEmpty) return
            replayStops(profileId)
            replayRemovals()
        } finally {
            replaying.value = false
        }
    }

    private suspend fun replayStops(profileId: Int): Unit = stopReplayMutex.withLock {
        val pending = TraktPendingSync.snapshot().stops.filter { it.profileId == profileId }
        if (pending.isEmpty()) return
        val headers = TraktScrobbleRepository.authorizedHeaders() ?: return
        val requestHeaders = mapOf("Accept" to "application/json", "Content-Type" to "application/json") + headers
        for (stop in pending) {
            if (ProfileRepository.activeProfileId != profileId) return
            val response = try {
                TraktScrobbleRepository.http.send("POST", "https://api.trakt.tv/scrobble/stop", requestHeaders, stop.body)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.w { "Queued Trakt stop replay failed: ${error.message}" }
                return
            }
            when (traktStopOutcome(response.status)) {
                TraktStopOutcome.DELIVERED, TraktStopOutcome.DROP -> TraktPendingSync.update { it.withoutStop(stop) }
                TraktStopOutcome.RETRY_LATER -> return
            }
        }
    }

    private suspend fun replayRemovals() {
        TraktPendingSync.snapshot().removals.forEach { removal ->
            TraktPendingSync.update { it.withoutRemoval(removal) }
            try {
                TraktHistoryService.removePlayback(removal.contentId, removal.season, removal.episode)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.w { "Queued Trakt removal replay failed: ${error.message}" }
                queueRemoval(removal.contentId, removal.season, removal.episode)
            }
        }
    }
}

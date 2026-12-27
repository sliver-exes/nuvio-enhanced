package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val TRAKT_PENDING_MAX_STOPS = 25
internal const val TRAKT_PENDING_MAX_REMOVALS = 100
internal const val TRAKT_PENDING_MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L

/** A scrobble stop that could not be delivered; [body] is the exact request body to replay. */
@Serializable
internal data class TraktPendingStop(
    val profileId: Int,
    val itemKey: String,
    val body: String,
    val createdAtMs: Long,
)

/** A Continue Watching removal whose remote playback delete could not be completed. */
@Serializable
internal data class TraktPendingRemoval(
    val contentId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val createdAtMs: Long,
)

@Serializable
internal data class TraktPendingSyncState(
    val stops: List<TraktPendingStop> = emptyList(),
    val removals: List<TraktPendingRemoval> = emptyList(),
) {
    val isEmpty: Boolean get() = stops.isEmpty() && removals.isEmpty()

    /** Newest stop per profile and item wins; the oldest entries fall off at the cap. */
    fun withStop(stop: TraktPendingStop): TraktPendingSyncState = copy(
        stops = (stops.filterNot { it.profileId == stop.profileId && it.itemKey == stop.itemKey } + stop)
            .takeLast(TRAKT_PENDING_MAX_STOPS),
    )

    fun withoutStop(stop: TraktPendingStop): TraktPendingSyncState = copy(stops = stops - stop)

    fun withRemoval(removal: TraktPendingRemoval): TraktPendingSyncState = copy(
        removals = (removals.filterNot {
            it.contentId == removal.contentId && it.season == removal.season && it.episode == removal.episode
        } + removal).takeLast(TRAKT_PENDING_MAX_REMOVALS),
    )

    fun withoutRemoval(removal: TraktPendingRemoval): TraktPendingSyncState = copy(removals = removals - removal)

    fun pruned(nowMs: Long): TraktPendingSyncState = copy(
        stops = stops.filter { nowMs - it.createdAtMs <= TRAKT_PENDING_MAX_AGE_MS },
        removals = removals.filter { nowMs - it.createdAtMs <= TRAKT_PENDING_MAX_AGE_MS },
    )
}

private val pendingSyncJson = Json { ignoreUnknownKeys = true }

internal fun decodeTraktPendingSync(payload: String?): TraktPendingSyncState =
    payload?.takeIf { it.isNotBlank() }
        ?.let { runCatching { pendingSyncJson.decodeFromString<TraktPendingSyncState>(it) }.getOrNull() }
        ?: TraktPendingSyncState()

internal fun encodeTraktPendingSync(state: TraktPendingSyncState): String =
    pendingSyncJson.encodeToString(state)

/** Durable (per profile) queue of Trakt writes that failed while offline or rate limited. */
internal object TraktPendingSync {
    private val log = Logger.withTag("TraktPendingSync")
    private val mutex = Mutex()

    suspend fun snapshot(): TraktPendingSyncState = mutex.withLock { load() }

    suspend fun update(transform: (TraktPendingSyncState) -> TraktPendingSyncState) {
        mutex.withLock {
            val next = transform(load().pruned(TraktPlatformClock.nowEpochMs()))
            runCatching {
                TraktLibraryStorage.savePendingSyncPayload(if (next.isEmpty) null else encodeTraktPendingSync(next))
            }.onFailure { error -> log.w { "Failed to save pending Trakt sync: ${error.message}" } }
        }
    }

    suspend fun clear() = update { TraktPendingSyncState() }

    private fun load(): TraktPendingSyncState =
        decodeTraktPendingSync(runCatching { TraktLibraryStorage.loadPendingSyncPayload() }.getOrNull())
}

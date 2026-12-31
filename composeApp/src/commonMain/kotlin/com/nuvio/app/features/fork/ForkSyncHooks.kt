package com.nuvio.app.fork

import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.rclone.RcloneTracking
import com.nuvio.app.features.tracking.TrackingAnimeIdMapper
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.TraktSettingsRepository
import com.nuvio.app.features.trakt.TraktPendingQueue
import com.nuvio.app.features.trakt.TraktPendingSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.nuvio.app.features.trakt.TraktStopOutcome
import com.nuvio.app.features.trakt.traktScrobbleRetryDelayMs
import com.nuvio.app.features.trakt.traktStopOutcome

/**
 * Area O4 (trakt, mdblist, simkl, sync, profiles, tracking ratings). Upstream files call these
 * one-liners, each marked `// fork:sync:<name>`; the map is docs/FORK-PATCHES-sync.md.
 */
object ForkSyncHooks {
    /** Connects the fork's library mirror (O3, ForkLibraryHooks) to the tracking settings. */
    fun install() {
        ForkLibraryHooks.trackerMirrorEnabled = { traktSettings().mirrorLibraryToTrackers }
        ForkLibraryHooks.trackerInitialCopyPending = { !traktSettings().libraryMirrorInitialCopyDone }
        ForkLibraryHooks.onTrackerInitialCopyDone = { TrackingSettingsRepository.markLibraryMirrorCopied() }
    }

    private fun traktSettings() = TraktSettingsRepository.let {
        it.ensureLoaded()
        it.uiState.value
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // fork:sync:stop-queue - scrobble stop that no attempt could deliver (offline, 429, 5xx)
    internal suspend fun traktStopFailed(profileId: Int, itemKey: String, body: String, status: Int?) {
        if (status == null || traktStopOutcome(status) == TraktStopOutcome.RETRY_LATER) {
            TraktPendingQueue.queueStop(profileId, itemKey, body)
        }
    }

    internal suspend fun traktStopDelivered(profileId: Int, itemKey: String) =
        TraktPendingQueue.supersedeStop(profileId, itemKey)

    internal fun traktRetryDelayMs(
        status: Int,
        attempt: Int,
        retryAfter: String?,
        retryDelayMs: Long,
        serverOverloadedDelayMs: Long,
    ): Long = traktScrobbleRetryDelayMs(status, attempt, retryAfter, retryDelayMs, serverOverloadedDelayMs)

    // fork:sync:removal-queue - DELETE /sync/playback that failed (offline or rate limited)
    internal suspend fun traktPlaybackRemoval(contentId: String, season: Int?, episode: Int?, complete: Boolean) {
        if (complete) {
            TraktPendingQueue.clearRemoval(contentId, season, episode)
        } else {
            TraktPendingQueue.queueRemoval(contentId, season, episode)
        }
    }

    // fork:sync:pending-clear - queued writes die with the account (disconnect / sign-out)
    internal fun traktClearPending() {
        scope.launch { runCatching { TraktPendingSync.clear() } }
    }

    // fork:sync:history-items - cloud marks and anime ids as the titles Trakt knows
    internal suspend fun traktHistoryItems(items: Collection<com.nuvio.app.features.watched.WatchedItem>) =
        com.nuvio.app.features.trakt.traktHistoryItems(items)

    // fork:sync:push-retry - a history write that did not land stays queued in the watched sync
    internal suspend fun traktHistoryPushFailed(status: Int?) {
        if (status == 401) com.nuvio.app.features.trakt.TraktAuthRepository.onPushUnauthorized()
        if (com.nuvio.app.features.trakt.traktHistoryPushFailed(status)) {
            throw com.nuvio.app.features.trakt.TraktPushRetryException("Trakt history write failed (${status ?: "no response"})")
        }
    }

    // fork:sync:push-retry - a confirmed write clears the "one 401 seen" state
    internal fun traktHistoryPushAccepted() = com.nuvio.app.features.trakt.TraktAuthRepository.onPushAccepted()

    // fork:sync:replay-pending - after every Trakt refresh
    internal suspend fun traktReplayPending(profileId: Int) = TraktPendingQueue.replay(profileId)

    // fork:sync:rclone-ids - a cloud (rclone) file key is not a Trakt id
    internal fun traktUsableContentId(contentId: String?): String? =
        contentId?.takeIf { it.isNotBlank() && RcloneTracking.fileKey(it) == null }

    internal fun traktUsableContentType(contentType: String?): String? =
        contentType?.takeIf { it.isNotBlank() && !it.equals(CloudLibraryContentType, ignoreCase = true) }

    // fork:sync:anime-ids - anime ids (kitsu, mal, anilist...) resolved to the IMDb id Trakt knows
    internal suspend fun animeImdbReference(media: TrackingMediaReference): TrackingMediaReference =
        TrackingAnimeIdMapper.toImdbReference(media)
}

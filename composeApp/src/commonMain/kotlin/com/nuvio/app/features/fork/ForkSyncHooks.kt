package com.nuvio.app.fork

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.BatchDownloadCoordinator
import com.nuvio.app.features.downloads.SmartDownloadsManager
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.player.SubtitleDevicePreferencesRepository
import com.nuvio.app.features.party.PartyAutoplaySettings
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.toSyncState
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileEditLockGate
import com.nuvio.app.features.profiles.ProfilePinLockout
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.forgetLocalProfileLock
import com.nuvio.app.features.streams.AnimePreferredAddonRepository
import com.nuvio.app.features.streams.PinnedStreamSourcesRepository
import com.nuvio.app.features.streams.StreamLanguagePreference
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.watchprogress.ContinueWatchingCardDisplayRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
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

    // fork:sync:profile-reload - fork-only per-profile repositories reload for the profile just selected
    internal fun profileSelected() {
        AnimePreferredAddonRepository.onProfileChanged()
        StreamLanguagePreference.onProfileChanged()
        PartyAutoplaySettings.onProfileChanged()
        PinnedStreamSourcesRepository.onProfileChanged()
        LiveTvRepository.onProfileChanged()
        ContinueWatchingCardDisplayRepository.onProfileChanged()
        clearProfileScopedState()
    }

    // fork:sync:profile-clear - meta cached under the previous profile's TMDB/language settings, Smart Downloads
    // pending deletions and an open batch plan must not outlive a profile switch (4.3.1 cleared all three)
    internal var profileScopedClears: List<() -> Unit> = listOf(
        { MetaDetailsRepository.clear() },
        { SmartDownloadsManager.clearLocalState() },
        { BatchDownloadCoordinator.clearLocalState() },
    )

    internal fun clearProfileScopedState() = profileScopedClears.forEach { it() }

    // fork:sync:profile-delete - a new profile reusing the index must not inherit the old subtitle style
    internal fun forgetProfileLocalSettings(profileIndex: Int) {
        SubtitleDevicePreferencesRepository.removeProfile(profileIndex)
    }

    // fork:sync:profile-delete - the deleted profile's tracker logins and lockout state go, and a
    // deleted active profile hands over to the profile the list now points at
    internal suspend fun profileDeleted(profileIndex: Int, wasActive: Boolean, userId: String = "") {
        forgetProfileLocalSettings(profileIndex)
        ProfilePinLockout.clear(profileIndex)
        forgetLocalProfileLock(profileIndex, userId, clearPinCache = true)
        com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered()
        TrackingProviderRegistry.removeStoredProfiles(listOf(profileIndex))
        if (!wasActive) return
        val fallback = ProfileRepository.state.value.activeProfile ?: return
        // A PIN-protected fallback is left to the profile switcher so its PIN is never skipped.
        if (fallback.profileIndex == profileIndex || fallback.pinEnabled) return
        ProfileRepository.selectProfile(fallback.profileIndex)
    }

    // fork:sync:pin-cleared - the server dropped the PIN: wipe the offline verifier and the biometric key;
    // false when either could not be confirmed (the editor then shows profile_pin_clear_cleanup_failed)
    internal suspend fun pinCleared(profileIndex: Int, userId: String): Boolean =
        forgetLocalProfileLock(profileIndex, userId, clearPinCache = true)

    // fork:sync:pin-throttle - offline PIN checks lock out after repeated misses
    internal fun pinLockedSeconds(profileIndex: Int): Int = ProfilePinLockout.lockedSeconds(profileIndex)
    internal fun pinRejected(profileIndex: Int): Int = ProfilePinLockout.recordFailure(profileIndex)
    internal fun pinAccepted(profileIndex: Int) = ProfilePinLockout.clear(profileIndex)

    // fork:sync:edit-gate - a locked profile's edit screen needs its PIN first; true while the gate shows
    @Composable
    internal fun profileEditLocked(profile: NuvioProfile?, isNew: Boolean, onCancel: () -> Unit, modifier: Modifier): Boolean =
        ProfileEditLockGate(profile, isNew, onCancel, modifier)

    // fork:sync:plugin-sync - plugin on/off choices ride the profile settings blob
    internal fun pluginSyncState(): JsonObject = PluginRepository.exportSyncState()
    internal fun applyPluginSyncState(state: JsonObject) = PluginRepository.applySyncState(state)
    internal fun pluginChoicesChanged(): Flow<String> =
        // The plugin state also changes while repositories refresh; only the synced choices count.
        PluginRepository.uiState.map { it.toSyncState() }.distinctUntilChanged().map { "plugins" }
}

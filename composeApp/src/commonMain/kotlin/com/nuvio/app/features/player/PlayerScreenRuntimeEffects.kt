package com.nuvio.app.features.player

import com.nuvio.app.features.streams.inSeasonStreams
import com.nuvio.app.features.fork.ForkPlayerHooks
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.party.PartyRepository
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.watchedShuffleEpisodes
import com.nuvio.app.features.shuffle.shuffleEpisodeProgress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.OfflineMetadataRepository
import com.nuvio.app.features.downloads.SmartDownloadsManager
import com.nuvio.app.features.downloads.GrowingLocalFiles
import com.nuvio.app.features.archive.ArchiveServers
import com.nuvio.app.features.archive.pick.ArchiveBrowse
import com.nuvio.app.features.downloads.isLocalPlaybackSource
import com.nuvio.app.features.downloads.SeekCaches
import com.nuvio.app.features.downloads.StreamingPriority
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.player.skip.buttonShowMs
import com.nuvio.app.features.player.skip.isSkipButtonWindow
import com.nuvio.app.features.player.skip.segmentCategory
import com.nuvio.app.features.player.skip.shouldAutoSkip
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.intervalsAtSeekPositions
import com.nuvio.app.features.servers.ServerPlayback
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.hasLikelyExpiringPlaybackCredentials
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val SKIP_INTERVAL_RESOLVE_TIMEOUT_MS = 4_000L

/**
 * Coarse view of the playback snapshot. The engine publishes a snapshot every 250ms, while the
 * effects below only care about the state flags and about the position at second granularity.
 */
private data class PlayerSnapshotSignals(
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isEnded: Boolean,
    val durationMs: Long,
    val positionSeconds: Long,
)

private fun savedDownloadSkipIntervals(videoId: String?): List<SkipInterval> =
    DownloadsRepository.findPlayableDownloadByVideoId(videoId)?.skipIntervals.orEmpty()
        .map { SkipInterval(it.startTime, it.endTime, it.type, it.provider) }

/**
 * True when the app already knows it has no usable connection or its addon hosts do not answer
 * (see [isOfflineCondition]). Unknown/Checking states are
 * treated as "not offline" so we never suppress work we are not sure about.
 */
internal fun isNetworkOffline(): Boolean =
    isOfflineCondition(NetworkStatusRepository.uiState.value.condition)

@Composable
private fun rememberNetworkCondition(): NetworkCondition {
    val uiState by remember { NetworkStatusRepository.uiState }.collectAsStateWithLifecycle()
    return uiState.condition
}

@Composable
internal fun PlayerScreenRuntime.BindPlayerRuntimeEffects() {
    val networkCondition = rememberNetworkCondition()
    val currentFeedback = liveGestureFeedback ?: gestureFeedback
    LaunchedEffect(currentFeedback) {
        if (currentFeedback != null) {
            renderedGestureFeedback = currentFeedback
        }
    }

    LaunchedEffect(parentMetaType, parentMetaId) {
        playerMeta = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        playerMetaVideos = playerMeta?.videos.orEmpty()
        if (playerMetaVideos.isEmpty()) {
            // Downloaded series keep their episode list on disk, so Next Episode works offline.
            OfflineMetadataRepository.getSavedMetaDetails(parentMetaId)?.let { saved ->
                playerMeta = playerMeta ?: saved
                playerMetaVideos = saved.videos
            }
        }
        if (playerMeta?.videos.isNullOrEmpty()) {
            // A local file starts first; its metadata is only a bonus (next episode, genres).
            if (isLocalPlaybackSource(activeSourceUrl)) delay(LOCAL_PLAYER_META_FETCH_DELAY_MS)
            if (!shouldFetchPlayerMeta(videosEmpty = true, offline = isNetworkOffline())) return@LaunchedEffect
            MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.let { meta ->
                playerMeta = meta
                playerMetaVideos = meta.videos
            }
        }
    }

    LaunchedEffect(metaUiState.meta, parentMetaType, parentMetaId) {
        val currentMeta = metaUiState.meta ?: return@LaunchedEffect
        if (currentMeta.type == parentMetaType && currentMeta.id == parentMetaId) {
            playerMeta = currentMeta
            playerMetaVideos = currentMeta.videos
        }
    }

    LaunchedEffect(currentStreamBingeGroup, currentStreamFilename, currentStreamInfoHash, parentMetaId) {
        val bg = currentStreamBingeGroup
        if (bg != null && parentMetaId.isNotBlank()) {
            BingeGroupCacheRepository.save(parentMetaId, bg, currentStreamFilename, currentStreamInfoHash)
        }
    }

    LaunchedEffect(activePlaybackKey, activeSourceUrl, activeSourceAudioUrl, activeSourceHeaders, activeSourceResponseHeaders) {
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        playbackSnapshotKey = null
        cancelNextEpisodeAutoPlay()
        isScrubbingTimeline = false
        scrubbingPositionMs = null
        liveGestureFeedback = null
        renderedGestureFeedback = null
        lockedOverlayVisible = false
        credentialRefreshJob?.cancel()
        credentialRefreshJob = null
        credentialRefreshAttemptedSourceUrl = null
        initialLoadCompleted = false
        lastProgressPersistEpochMs = 0L
        previousIsPlaying = false
        pendingSeekScrobbleRestart = false
        seekProgressSyncJob?.cancel()
        seekProgressSyncJob = null
        accumulatedSeekResetJob?.cancel()
        accumulatedSeekResetJob = null
        accumulatedSeekState = null
        speedBoostRestoreSpeed = null
        preferredAudioSelectionApplied = false
        appliedAudioPreferences = null
        preferredSubtitleSelectionApplied = false
        isUserExplicitAudioSelection = false
        isUserExplicitSubtitleSelection = false
        hasScannedTextTracksOnce = false
        clearAutoSubtitleState()
        wasAutoSubtitleVolumeMuted = false
        selectedSubtitleIndex = -1
        selectedAddonSubtitleId = null
        useCustomSubtitles = false
        showSourcesPanel = false
        showEpisodesPanel = false
        showChaptersPanel = false
        showDiscTitlesPanel = false
        chapters = emptyList()
        chaptersLoadedForSourceUrl = null
        clearChapterSkipState()
        episodeStreamsPanelState = EpisodeStreamsPanelState()
        PlayerStreamsRepository.clearEpisodeStreams()
        resetAddonSubtitlesIfSourceChanged()
        WatchProgressRepository.ensureLoaded()
    }

    // A source that does not finish loading within the configured time counts as failed when
    // falling back to the next source. It has an effect only where that fallback applies. A
    // torrent is only timed from when its loopback URL exists: the engine bounds the metadata
    // phase with its own timeouts, which are longer than this one.
    LaunchedEffect(
        activePlaybackKey,
        activeSourceUrl,
        activeSourceAudioUrl,
        activeSourceHeaders,
        activeSourceResponseHeaders,
        activeTorrentInfoHash,
        p2pSettingsUiState.p2pEnabled,
        p2pResolvedSourceUrl,
    ) {
        val awaitingP2pUrl = activeTorrentInfoHash != null &&
            P2pSettingsRepository.isVisible &&
            p2pSettingsUiState.p2pEnabled
        if (!shouldStartSourceStartupCountdown(awaitingP2pUrl, p2pResolvedSourceUrl)) return@LaunchedEffect
        val startupTimeoutSeconds = playerSettingsUiState.streamAutoPlayFallbackStartupTimeoutSeconds
        delay(startupTimeoutSeconds * 1_000L)
        if (!initialLoadCompleted && errorMessage == null) {
            tryFallbackToNextSourceAfterError(
                getString(Res.string.player_error_source_startup_timeout, startupTimeoutSeconds),
            )
        }
    }

    LaunchedEffect(
        activeTorrentInfoHash,
        activeTorrentFileIdx,
        activeTorrentFilename,
        activeTorrentTrackers,
        p2pSettingsUiState.p2pEnabled,
    ) {
        val infoHash = activeTorrentInfoHash
        if (infoHash == null) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }
        if (!P2pSettingsRepository.isVisible || !p2pSettingsUiState.p2pEnabled) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }

        p2pResolvedSourceUrl = null
        val requestedFileIdx = activeTorrentFileIdx
        val requestedFilename = activeTorrentFilename
        val requestedTrackers = activeTorrentTrackers
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        initialLoadCompleted = false

        try {
            val localUrl = P2pStreamingEngine.startStream(
                P2pStreamRequest(
                    infoHash = infoHash,
                    fileIdx = requestedFileIdx,
                    filename = requestedFilename,
                    trackers = requestedTrackers,
                ),
            )
            if (activeTorrentInfoHash == infoHash && activeTorrentFileIdx == requestedFileIdx) {
                activeSourceAudioUrl = null
                activeSourceHeaders = emptyMap()
                activeSourceResponseHeaders = emptyMap()
                p2pResolvedSourceUrl = localUrl
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val message = getString(
                Res.string.player_error_failed_start_torrent,
                error.message ?: genericUnknownLabel,
            )
            // Must run before initialLoadCompleted is set: the fallback does not apply after that.
            if (tryFallbackToNextSourceAfterError(message)) return@LaunchedEffect
            errorMessage = message
            controlsVisible = !playerControlsLocked
            initialLoadCompleted = true
        }
    }

    LaunchedEffect(p2pStreamingState, activeTorrentInfoHash) {
        val state = p2pStreamingState
        if (activeTorrentInfoHash != null && state is P2pStreamingState.Error) {
            val message = getString(Res.string.player_error_torrent, state.message)
            if (tryFallbackToNextSourceAfterError(message)) return@LaunchedEffect
            // The snapshot is cleared below, and the next source has to go on from here.
            continueFrom(reachedPositionMs())
            p2pResolvedSourceUrl = null
            playerController = null
            playerControllerSourceUrl = null
            playbackSnapshot = PlayerPlaybackSnapshot()
            initialLoadCompleted = true
            errorMessage = message
            controlsVisible = !playerControlsLocked
        }
    }

    LaunchedEffect(playbackSession.videoId) {
        subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(playbackSession.videoId) ?: 0
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    LaunchedEffect(playerController, subtitleDelayMs) {
        playerController?.setSubtitleDelayMs(subtitleDelayMs)
    }

    BindAudioDelayEffects()
    BindAudioAmplificationEffects()
    BindNightModeEffects()
    BindHdrEffects()

    LaunchedEffect(selectedAddonSubtitleId, useCustomSubtitles, activeSourceUrl) {
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    val activeStyle = activeSubtitleStyle
    LaunchedEffect(playerController, activeStyle) {
        playerController?.applySubtitleStyle(activeStyle)
    }

    // iOS recognises hardware keys in the mpv view controller, because its UIKit view can hold
    // first responder at moments when the Compose surface does not. It only reports which
    // shortcut was pressed — the action itself still runs through the shared runtime dispatcher.
    DisposableEffect(playerController) {
        playerController?.setKeyboardShortcutHandler(::handleKeyboardShortcut)
        onDispose { playerController?.setKeyboardShortcutHandler(null) }
    }

    val platformKeyboardShortcutsEnabled = !isAnyOverlayVisible && !playerControlsLocked
    LaunchedEffect(playerController, platformKeyboardShortcutsEnabled) {
        playerController?.setKeyboardShortcutsEnabled(platformKeyboardShortcutsEnabled)
    }

    val subtitlePreferenceKey = listOf(
        playerSettingsUiState.preferredSubtitleLanguage,
        playerSettingsUiState.secondaryPreferredSubtitleLanguage.orEmpty(),
        subtitleStyle.useForcedSubtitles,
    ).joinToString("|")
    var lastSubtitlePreferenceKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        playerController,
        subtitlePreferenceKey,
        preferredSubtitleSelectionApplied,
        selectedSubtitleIndex,
        selectedAddonSubtitleId,
        useCustomSubtitles,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val preferenceChanged = lastSubtitlePreferenceKey != null &&
            lastSubtitlePreferenceKey != subtitlePreferenceKey
        lastSubtitlePreferenceKey = subtitlePreferenceKey

        controller.applySubtitlePreferences(
            preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            useForcedSubtitles = subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = preferredSubtitleSelectionApplied,
            hasActiveSubtitle = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null,
            useCustomSubtitles = useCustomSubtitles,
        )

        if (preferenceChanged) {
            preferredSubtitleSelectionApplied = false
            refreshTracks()
        }
    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        activePlaybackSourceUrl,
        p2pResolvedSourceUrl,
        title,
        activeStreamTitle,
        activeLogo,
        activeSeasonNumber,
        activeEpisodeNumber,
        activeEpisodeTitle,
        poster,
        background,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val controllerSourceUrl = playerControllerSourceUrl ?: return@LaunchedEffect
        if (!isControllerOnActivePlayback(controllerSourceUrl)) return@LaunchedEffect
        controller.updateNowPlayingMetadata(buildNowPlayingInfo())
    }

    LaunchedEffect(
        activeSourceUrl,
        p2pResolvedSourceUrl,
        addonSubtitleFetchKey,
        networkCondition,
    ) {
        if (isLocalPlaybackSource(activeSourceUrl) && externalSubtitles.isNotEmpty()) return@LaunchedEffect
        val fetchKey = addonSubtitleFetchKey ?: return@LaunchedEffect
        // For P2P streams, wait until the local engine URL is available before
        // triggering the fetch so that hash computation can use the real HTTP URL.
        if (activeTorrentInfoHash != null && p2pResolvedSourceUrl == null) return@LaunchedEffect
        val effectiveFetchKey = if (p2pResolvedSourceUrl != null) "$fetchKey|p2p" else fetchKey
        if (autoFetchedAddonSubtitlesForKey == effectiveFetchKey) return@LaunchedEffect
        // Offline: leave the key unset so the fetch can run once connectivity returns.
        // Local files: leave it to the subtitle panel.
        if (!shouldAutoFetchAddonSubtitles(activeSourceUrl, offline = isNetworkOffline())) return@LaunchedEffect
        autoFetchedAddonSubtitlesForKey = effectiveFetchKey
        fetchAddonSubtitlesForActiveItem()
    }

    LaunchedEffect(
        playerController, playerControllerSourceUrl, activeSourceUrl, activePlaybackSourceUrl, p2pResolvedSourceUrl,
        preferredAudioLanguageTargets,
    ) {
        if (isControllerOnActivePlayback()) {
            applyPreferredAudioTrack(preferredAudioLanguageTargets)
        }
    }

    LaunchedEffect(activeSourceUrl, preferredAudioLanguageTargets) {
        refreshServerTracks()
        applyPreferredServerAudioTrack()
    }

    LaunchedEffect(playbackSnapshot.isLoading, playerController, preferredAudioLanguageTargets) {
        if (!playbackSnapshot.isLoading && playerController != null) {
            refreshTracks()
        }
    }

    LaunchedEffect(
        playbackSnapshot.isLoading,
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        playerSettingsUiState.androidExoChaptersEnabled,
    ) {
        clearChaptersIfDisabled()
        if (!playbackSnapshot.isLoading) loadChaptersIfNeeded()
    }

    LaunchedEffect(playbackSnapshot.chapters, chapters, playerSettingsUiState.androidExoChaptersEnabled) {
        adoptSnapshotChaptersIfNeeded()
    }

    LaunchedEffect(
        playerController,
        playbackSnapshot.isLoading,
        preferredAudioSelectionApplied,
        preferredSubtitleSelectionApplied,
        trackPreferenceRestoreApplied,
        addonSubtitles,
        isLoadingAddonSubtitles,
    ) {
        if (playerController == null || playbackSnapshot.isLoading) {
            return@LaunchedEffect
        }
        if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
            // Addon subtitles usually arrive after the first selection pass; one of them may rank higher.
            if (addonSubtitles.isNotEmpty() && !isLoadingAddonSubtitles) refreshTracks()
            return@LaunchedEffect
        }

        repeat(10) {
            refreshTracks()
            if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
                return@LaunchedEffect
            }
            delay(300)
        }
    }

    // A pending carry-over is re-applied as soon as the new engine exposes its tracks; poll
    // briefly, then give up.
    LaunchedEffect(playerController, pendingEngineSwitchTrackPreference != null) {
        if (playerController == null) return@LaunchedEffect
        if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect

        repeat(30) {
            refreshTracks()
            if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect
            delay(300)
        }

        val pending = pendingEngineSwitchTrackPreference ?: return@LaunchedEffect
        if (playerController?.playbackEngine == pending.targetEngine) {
            // The new engine never exposed a matching track: drop the carry-over.
            clearPendingEngineSwitchTrackPreference()
        }    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        activePlaybackSourceUrl,
        p2pResolvedSourceUrl,
        playbackSnapshot.isLoading,
        playbackSnapshot.durationMs,
        activeInitialPositionMs,
        activeInitialProgressFraction,
        initialSeekApplied,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val controllerSourceUrl = playerControllerSourceUrl ?: return@LaunchedEffect
        if (!isControllerOnActivePlayback(controllerSourceUrl)) return@LaunchedEffect
        if (initialSeekApplied || playbackSnapshot.isLoading) return@LaunchedEffect
        if (isPartySynced && PartyRepository.playback.value != null) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        val progressFraction = activeInitialProgressFraction
            ?.takeIf { it > 0f }
            ?.coerceIn(0f, 1f)
        val targetPositionMs = when {
            activeInitialPositionMs > 0L -> activeInitialPositionMs
            progressFraction != null && playbackSnapshot.durationMs > 0L -> {
                (playbackSnapshot.durationMs.toDouble() * progressFraction.toDouble()).toLong()
            }
            progressFraction != null -> return@LaunchedEffect
            else -> 0L
        }
        // A source that cannot seek just starts from the beginning.
        if (targetPositionMs <= 0L || playbackSnapshot.seekBlocked) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        reachedPosition.onSeek(targetPositionMs)
        controller.seekTo(targetPositionMs)
        initialSeekApplied = true
    }

    BindPlayerUiVisibilityEffects()
    BindPlayerMetadataAndSkipEffects()
    BindPartyEffects()
    BindDiscordRpcEffects()

    // A rolling seek cache sizes the part it keeps behind the playhead from the duration.
    val knownDurationMs by remember(this) { derivedStateOf { playbackSnapshot.durationMs } }
    LaunchedEffect(activeSourceUrl, knownDurationMs) {
        if (knownDurationMs > 0L) SeekCaches.session(activeSourceUrl)?.durationKnown(knownDurationMs)
    }

    DisposableEffect(activeSourceUrl) {
        val effectSourceUrl = activeSourceUrl
        onDispose {
            StreamingPriority.onPlaybackStopped()
            ServerPlayback.stop(effectSourceUrl)
            // Only the session that still plays this URL is closed; a newer one keeps playing.
            UsenetPlayback.release(effectSourceUrl)
            // A growing download's loopback server lives as long as its player.
            GrowingLocalFiles.release(effectSourceUrl)
            // The loopback server of a zip played without extracting goes with its player.
            ArchiveServers.release(effectSourceUrl)
            // Subtitle files written for that playback are removed with it.
            ArchiveBrowse.onPlaybackEnded(effectSourceUrl)
            // A seek cache lives as long as its player; a download that took it over keeps the file.
            SeekCaches.release(effectSourceUrl)
        }
    }

    DisposableEffect(Unit) {
        SmartDownloadsManager.onPlayerEntered(
            sourceUrl = activeSourceUrl,
            parentMetaId = playbackSession.parentMetaId,
            season = activeSeasonNumber,
            episode = activeEpisodeNumber,
            videoId = playbackSession.videoId,
        )
        PlayerStreamsRepository.pauseSearchForPlayback()
        onDispose {
            SmartDownloadsManager.scheduleExitFlush()
            args.launchId?.let { launchId ->
                PlayerLaunchStore.update(launchId) { currentLaunch(it) }
                // The player is gone: release the launch payload once the restore window has
                // passed (a configuration change recreates the composition and the player
                // re-reads its launch from the store).
                PlayerLaunchStore.markExited(launchId)
            }
            playerController?.clearNowPlayingInfo()
            P2pStreamingEngine.shutdown()
            cancelNextEpisodePreload()
            PlayerStreamsRepository.clearAll()
        }
    }

    DisposableEffect(playbackSession.videoId, activeSourceUrl, activeSourceAudioUrl) {
        val effectVideoId = playbackSession.videoId
        val effectSourceUrl = activeSourceUrl
        val effectSourceAudioUrl = activeSourceAudioUrl
        onDispose {
            if (
                playbackSession.videoId == effectVideoId &&
                activeSourceUrl == effectSourceUrl &&
                activeSourceAudioUrl == effectSourceAudioUrl
            ) {
                flushWatchProgress()
            } else if (playbackSession.videoId != effectVideoId) {
                SmartDownloadsManager.flushPendingWatchedDeletions()
            }
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerUiVisibilityEffects() {
    val folded = LocalFold.current != null
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!playbackSnapshot.isPlaying && !playbackSnapshot.isLoading) {
            emitBackgroundStopScrobble()
        }
    }

    // The engine publishes a playback snapshot every 250ms. Reading the raw snapshot here
    // would restart these effects four times per second, so the state flags and the position
    // are read through a derived state that only changes when the values really change.
    val snapshotSignals by remember(this) {
        derivedStateOf {
            val snapshot = playbackSnapshot
            PlayerSnapshotSignals(
                isPlaying = snapshot.isPlaying,
                isLoading = snapshot.isLoading,
                isEnded = snapshot.isEnded,
                durationMs = snapshot.durationMs,
                positionSeconds = snapshot.positionMs / 1000L,
            )
        }
    }

    LaunchedEffect(
        folded,
        controlsVisible,
        controlsActivityTick,
        isScrubbingTimeline,
        isTouchingTimeline,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        showParentalGuide,
        showSpeedPanel,
        showToolbarCustomizer,
        errorMessage,
    ) {
        if (
            !controlsVisible ||
            isScrubbingTimeline ||
            isTouchingTimeline ||
            !playbackSnapshot.isPlaying ||
            playbackSnapshot.isLoading ||
            showParentalGuide ||
            showSpeedPanel ||
            showToolbarCustomizer ||
            errorMessage != null
        ) {
            return@LaunchedEffect
        }
        delay(if (folded) 5000 else 3500)
        controlsVisible = false
    }

    LaunchedEffect(playerControlsLocked, lockedOverlayVisible) {
        if (!playerControlsLocked || !lockedOverlayVisible) return@LaunchedEffect
        delay(PlayerLockedOverlayDurationMs)
        lockedOverlayVisible = false
    }

    LaunchedEffect(
        playerSettingsUiState.pauseOverlayEnabled,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.durationMs,
        errorMessage,
        stillWatchingCountdown != null,
    ) {
        pausedOverlayVisible = false
        if (!playerSettingsUiState.pauseOverlayEnabled || playbackSnapshot.isPlaying || playbackSnapshot.isLoading || playbackSnapshot.durationMs <= 0L || errorMessage != null ||
            stillWatchingCountdown != null
        ) {
            return@LaunchedEffect
        }
        delay(5000)
        pausedOverlayVisible = true
    }

    // Keyed on the position in whole seconds: the work below (server progress reporting, the
    // scrobble state machine and the 60s persist tick) does not need the 250ms resolution of
    // the engine snapshot, and restarting it that often steals time from the decoder.
    LaunchedEffect(
        snapshotSignals.positionSeconds,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.isEnded,
        snapshotSignals.durationMs,
    ) {
        if (playbackSnapshot.isEnded) StreamingPriority.onPlaybackStopped()
        ServerPlayback.onPlaybackSnapshot(
            url = activeSourceUrl,
            positionMs = playbackSnapshot.positionMs,
            isPlaying = playbackSnapshot.isPlaying,
            isLoading = playbackSnapshot.isLoading,
            isEnded = playbackSnapshot.isEnded,
        )
        if (playbackSnapshot.endedEarly) ForkPlayerHooks.onEndedEarly(this@BindPlayerUiVisibilityEffects) // fork:player:ended-early
        if (playbackSnapshot.isEnded || playbackSnapshot.endedEarly) {
            // The end counts as 100%; a stream that died mid-way stops at its real position.
            flushWatchProgress(
                TrackingScrobbleAction.STOP,
                completionPercent = 100f.takeIf { playbackSnapshot.isEnded },
            )
            previousIsPlaying = false
            pendingSeekScrobbleRestart = false
            return@LaunchedEffect
        }

        if (previousIsPlaying && !playbackSnapshot.isPlaying && !playbackSnapshot.isLoading) {
            pendingSeekScrobbleRestart = false
            flushWatchProgress(TrackingScrobbleAction.PAUSE)
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                emitBackgroundStopScrobble()
            }
        }

        if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitAddonPlayerEvent(AddonPlayerAction.START)
        }

        if (playbackSnapshot.isPlaying && pendingSeekScrobbleRestart) {
            pendingSeekScrobbleRestart = false
            if (hasRequestedScrobbleStartForCurrentItem) {
                emitTrackingSeekScrobbleStart()
            } else {
                emitTrackingScrobbleStart()
            }
        } else if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitTrackingScrobbleStart()
        }

        if (!playbackSnapshot.isLoading) {
            previousIsPlaying = playbackSnapshot.isPlaying
        }
        if (playbackSnapshot.isPlaying) {
            persistPlaybackProgressTick()
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerMetadataAndSkipEffects() {
    val networkCondition = rememberNetworkCondition()
    val shuffleProfile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    val shuffleSettings = remember(shuffleProfile, profileId, parentMetaId, parentMetaType) {
        val profile = if (profileId == com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) shuffleProfile
            else EpisodeShuffleRepository.readProfile(profileId)
        profile.settings(parentMetaId, parentMetaType)
    }

    LaunchedEffect(
        activeVideoId,
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        playerSettingsUiState.showParentalGuide,
    ) {
        parentalWarnings = emptyList()
        showParentalGuide = false
        parentalGuideHasShown = false
        playbackStartedForParentalGuide = false
    }

    // Only fetches. A connectivity change must never reset what the guide or the skip logic
    // already did for this episode, so the reset above does not depend on the network.
    LaunchedEffect(
        activeVideoId,
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        playerSettingsUiState.showParentalGuide,
        networkCondition,
    ) {
        // The guide is only shown when the setting is enabled, and it needs the network.
        if (!playerSettingsUiState.showParentalGuide) return@LaunchedEffect
        if (networkCondition != NetworkCondition.Online) return@LaunchedEffect
        if (parentalWarnings.isNotEmpty() || parentalGuideHasShown) return@LaunchedEffect

        val imdbId = resolveParentalGuideImdbId() ?: return@LaunchedEffect
        val guide = ParentalGuideRepository.getParentalGuide(imdbId) ?: return@LaunchedEffect
        parentalWarnings = buildParentalWarnings(guide, parentalGuideLabels)

        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(playbackSnapshot.isPlaying, parentalWarnings) {
        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    val skipLookupDurationSec = (playbackSnapshot.durationMs / 1000L).toInt().takeIf { it > 0 }

    LaunchedEffect(
        activeVideoId, parentMetaId, parentMetaType, contentType, activeSeasonNumber, activeEpisodeNumber,
        playerSettingsUiState.skipIntroEnabled,
    ) {
        skipIntervals = emptyList()
        contentEndIntervals = emptyList()
        apiSkipIntervals = emptyList()
        clearChapterSkipState()
        autoSkippedIntervals.clear()
        lastManualSkipSeekPositions = null
        activeSkipInterval = null
        skipIntervalDismissed = false
        showNextEpisodeCard = false
        nextEpisodeCardDismissed = false
        cancelNextEpisodeAutoPlay()
    }

    // Movie lookup. Kept apart from the reset above so a network change only retries the
    // fetch while nothing was found, and never clears skip state or the next-episode card.
    LaunchedEffect(
        activeVideoId, parentMetaId, parentMetaType, contentType,
        playerSettingsUiState.skipIntroEnabled, networkCondition,
    ) {
        val vid = activeVideoId
        val isMovie = (contentType ?: parentMetaType).equals("movie", ignoreCase = true)

        // The credits marker is resolved whether or not the skip buttons are on, because it also tells
        // the tracker where the content ends. The repository caches the answer, so with skipping on
        // this is the request the skip button makes anyway, not a second one.
        launch {
            contentEndIntervals = resolveCreditsMarkerIntervals(isMovie = isMovie, vid = vid)
        }

        if (!playerSettingsUiState.skipIntroEnabled) return@LaunchedEffect
        if (isMovie) {
            if (apiSkipIntervals.isNotEmpty()) return@LaunchedEffect
            // Same as the episode lookup: offline, use the intervals saved with the download.
            if (isNetworkOffline()) {
                apiSkipIntervals = savedDownloadSkipIntervals(vid)
                recomputeMergedSkipIntervals()
                return@LaunchedEffect
            }
            val api = SkipIntroRepository.getMovieSkipIntervals(parentMetaId, vid)
            DownloadsRepository.rememberSkipIntervals(vid, api)
            apiSkipIntervals = api.ifEmpty { savedDownloadSkipIntervals(vid) }
            recomputeMergedSkipIntervals()
            return@LaunchedEffect
        }
    }

    // Separate from the reset above so a late duration doesn't cancel the next-episode autoplay.
    // The lookup starts as soon as the episode is known, so an intro near the start is not missed
    // while the player is still preparing. AniSkip times are per release cut, so it only answers
    // once the file's length is known; that second pass is needed only while no opening is found.
    LaunchedEffect(
        activeVideoId, parentMetaId, parentMetaType, contentType, activeSeasonNumber, activeEpisodeNumber,
        playerSettingsUiState.skipIntroEnabled, networkCondition, skipLookupDurationSec,
    ) {
        val season = activeSeasonNumber
        val episode = activeEpisodeNumber
        val vid = activeVideoId
        if (!playerSettingsUiState.skipIntroEnabled) return@LaunchedEffect
        if ((contentType ?: parentMetaType).equals("movie", ignoreCase = true)) return@LaunchedEffect
        if (season == null || episode == null || vid == null) return@LaunchedEffect
        if (skipLookupDurationSec != null && apiSkipIntervals.any { segmentCategory(it.type) == "opening" }) {
            return@LaunchedEffect
        }
        // Skip intervals come from remote providers: offline, use the ones saved with the download.
        if (isNetworkOffline()) {
            apiSkipIntervals = savedDownloadSkipIntervals(vid)
            recomputeMergedSkipIntervals()
            return@LaunchedEffect
        }

        launch {
            // Bounded so a slow provider never stalls the player.
            val intervals = withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                val imdbFromContent = parentMetaId.takeIf { it.startsWith("tt") }
                    ?: (metaUiState.meta ?: playerMeta)
                        ?.takeIf { it.id == parentMetaId }
                        ?.imdbId
                        ?.takeIf { it.startsWith("tt") }
                SkipIntroRepository.getEpisodeSkipIntervals(
                    videoId = vid,
                    season = season,
                    episode = episode,
                    imdbFromContent = imdbFromContent,
                    durationSec = skipLookupDurationSec,
                )
            }
            if (!intervals.isNullOrEmpty()) DownloadsRepository.rememberSkipIntervals(vid, intervals)
            apiSkipIntervals = intervals?.ifEmpty { savedDownloadSkipIntervals(vid) }
                ?: savedDownloadSkipIntervals(vid).ifEmpty { return@launch }
            recomputeMergedSkipIntervals()
        }
    }

    // fork:perf:skip-effect-key - with no intervals the key ignores position ticks, so the effect stops restarting 4x/s
    LaunchedEffect(
        if (skipIntervals.isEmpty()) 0L else playbackSnapshot.positionMs,
        playbackSnapshot.durationMs, playbackSnapshot.isPlaying, skipIntervals,
        playerSettingsUiState.autoSkipSegmentTypes,
        playerSettingsUiState.skipIntroEnabled, isScrubbingTimeline, initialSeekApplied,
        lastManualSkipSeekPositions,
    ) {
        recomputeChapterSkipIntervalsIfNeeded()
        if (skipIntervals.isEmpty() || playbackSnapshot.discExtraPlaying) {
            activeSkipInterval = null
            return@LaunchedEffect
        }
        val positionMs = playbackSnapshot.positionMs
        val positionSec = positionMs / 1000.0
        lastManualSkipSeekPositions?.let { (fromMs, toMs) ->
            autoSkippedIntervals += skipIntervals.intervalsAtSeekPositions(fromMs, toMs)
        }
        val offsetSeconds = playerSettingsUiState.skipIntroOffsetSeconds
        val durationMs = playbackSnapshot.durationMs
        val eligible = skipIntervals.mapNotNull { interval ->
            if (!interval.isSkipButtonWindow(positionMs, offsetSeconds)) return@mapNotNull null
            val action = interval.internalSkipAction(skipIntervals, durationMs) ?: return@mapNotNull null
            interval to action
        }
        val current = (eligible.filter { (interval, _) -> positionSec >= interval.startTime }.ifEmpty { eligible })
            .maxByOrNull { (_, action) -> action.targetMs }
            ?.first
        if (current != activeSkipInterval) {
            if (current != null) {
                // Keep dismissed state when replacing same segment type (e.g. API recap -> chapter recap)
                val keepDismissed = activeSkipInterval != null &&
                    segmentCategory(activeSkipInterval?.type ?: "") == segmentCategory(current.type)
                activeSkipInterval = current
                if (!keepDismissed) skipIntervalDismissed = false
            } else if (activeSkipInterval != null) {
                // Position is outside all intervals. Keep the button only if the same type
                // starts within 2s (chapter replacing API with a slightly later start).
                val posSec = playbackSnapshot.positionMs / 1000.0
                val nearby = skipIntervals.firstOrNull {
                    segmentCategory(it.type) == segmentCategory(activeSkipInterval?.type ?: "") &&
                        posSec < it.startTime &&
                        it.startTime - posSec <= 2.0
                }
                if (nearby != null) {
                    activeSkipInterval = nearby
                } else {
                    activeSkipInterval = null
                    skipIntervalDismissed = false
                }
            }
        }
        val controller = playerController
        val autoSkip = if (controller != null &&
            isControllerOnActivePlayback() &&
            playerSettingsUiState.skipIntroEnabled && playbackSnapshot.isPlaying &&
            !isScrubbingTimeline && initialSeekApplied && !isPartyControlLocked &&
            !playbackSnapshot.seekBlocked
        ) {
            eligible.filter { (interval, _) ->
                positionMs >= interval.buttonShowMs(offsetSeconds) &&
                    interval.shouldAutoSkip(playerSettingsUiState.autoSkipSegmentTypes) &&
                    interval !in autoSkippedIntervals
            }.maxByOrNull { (_, action) -> action.targetMs }
        } else {
            null
        }
        if (controller != null && autoSkip != null) {
            val (interval, action) = autoSkip
            val seekPositionMs = action.seekTargetMs(positionMs, durationMs)
            val notification = interval.autoSkipNotificationMessage(seekPositionMs)
            autoSkippedIntervals.add(interval)
            reachedPosition.onSeek(seekPositionMs)
            controller.seekTo(seekPositionMs)
            scheduleProgressSyncAfterSeek(seekPositionMs)
            publishPartyPlayback(positionMs = seekPositionMs)
            skipIntervalDismissed = true
            notification?.let { NuvioToastController.show(it, AUTO_SKIP_NOTIFICATION_DURATION_MS) }
        }
    }

    LaunchedEffect(
        playerMetaVideos,
        shuffleSettings,
        profileId,
        parentMetaId,
        activeSeasonNumber,
        activeEpisodeNumber,
        watchProgressUiState.entries,
        watchedUiState.watchedKeys,
    ) {
        if (!isSeries || playerMetaVideos.isEmpty()) {
            nextEpisodeInfo = null
            return@LaunchedEffect
        }
        val curSeason = activeSeasonNumber ?: return@LaunchedEffect
        val curEpisode = activeEpisodeNumber ?: return@LaunchedEffect
        val nextVideo = if (shuffleSettings.enabled) {
            EpisodeShuffleRepository.shuffle.select(
                profileId, parentMetaId, playerMetaVideos, shuffleSettings.includeWatched,
                watchedShuffleEpisodes(parentMetaId, parentMetaType, playerMetaVideos, watchedUiState.watchedKeys),
                shuffleEpisodeProgress(parentMetaId, watchProgressUiState.entries),
                ShuffleSurface.PLAYBACK, current = curSeason to curEpisode,
            )
        } else {
            EpisodeShuffleRepository.shuffle.clearSelection(profileId, parentMetaId, ShuffleSurface.PLAYBACK)
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = playerMetaVideos,
                currentSeason = curSeason,
                currentEpisode = curEpisode,
            )
        }
        val nextSeason = nextVideo?.season
        val nextEpisode = nextVideo?.episode
        nextEpisodeInfo = if (nextVideo != null && nextSeason != null && nextEpisode != null) {
            val playbackVideoId = buildPlaybackVideoId(
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
                fallbackVideoId = nextVideo.id,
            )
            val isWatched = watchProgressUiState.progressForVideo(
                videoId = playbackVideoId,
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
            )?.isEffectivelyCompleted == true || WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = nextVideo,
            )
            NextEpisodeInfo(
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
                title = nextVideo.title,
                thumbnail = nextVideo.thumbnail,
                overview = nextVideo.overview,
                released = nextVideo.released,
                hasAired = PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released),
                isWatched = isWatched,
                unairedMessage = if (!PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released)) {
                    "$airsPrefix ${nextVideo.released ?: tbaLabel}"
                } else null,
            )
        } else null
    }

    LaunchedEffect(playbackSnapshot.isEnded) {
        if (playbackSnapshot.isEnded && nextEpisodeCardDismissed &&
            playerSettingsUiState.streamAutoPlayNextEpisodeEnabled &&
            nextEpisodeInfo?.hasAired == true
        ) {
            nextEpisodeCardDismissed = false
        }
    }

    LaunchedEffect(
        activePlaybackKey,
        playbackSnapshot,
        playbackSnapshotKey,
        initialSeekApplied,
        isScrubbingTimeline,
        errorMessage,
        nextEpisodeInfo,
        skipIntervals,
        playerSettingsUiState.nextEpisodeThresholdMode,
        playerSettingsUiState.nextEpisodeThresholdPercent,
        playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
        nextEpisodeCardDismissed,
    ) {
        val shouldShow = nextEpisodeInfo != null && !nextEpisodeCardDismissed && !playbackSnapshot.discExtraPlaying &&
            isAtNextEpisodeThreshold()
        if (nextEpisodeAutoPlayAutomatic &&
            (!shouldShow || !playerSettingsUiState.streamAutoPlayNextEpisodeEnabled)
        ) {
            cancelNextEpisodeAutoPlay()
        }
        if (shouldShow && !showNextEpisodeCard) {
            showNextEpisodeCard = true
            val autoPlayNextEpisode = playerSettingsUiState.streamAutoPlayNextEpisodeEnabled
            val nextEpisodeHasAired = nextEpisodeInfo?.hasAired == true
            when {
                // Only the party host advances episodes, so guests get neither autoplay nor the prompt.
                isPartyControlLocked -> Unit
                shouldEnterStillWatchingPrompt(
                    stillWatchingEnabled = playerSettingsUiState.stillWatchingEnabled,
                    autoPlayNextEpisodeEnabled = autoPlayNextEpisode,
                    nextEpisodeHasAired = nextEpisodeHasAired,
                    consecutiveAutoPlayCount = consecutiveAutoPlayCount,
                    threshold = playerSettingsUiState.stillWatchingEpisodeThreshold,
                ) -> enterStillWatchingPrompt()
                autoPlayNextEpisode && nextEpisodeHasAired -> playNextEpisode(automatic = true)
            }
        } else if (!shouldShow && (stillWatchingCountdown == null || nextEpisodeInfo == null)) {
            showNextEpisodeCard = false
            cancelStillWatchingPrompt()
        }
    }

    LaunchedEffect(isMoviePlayback, playerSettingsUiState.movieRecommendationsEnabled, playerMeta?.id, playerMeta?.moreLikeThisSource) {
        val meta = playerMeta
        if (!isMoviePlayback || !playerSettingsUiState.movieRecommendationsEnabled || meta == null || meta.id != parentMetaId) {
            playerMoreLikeThis = null
            return@LaunchedEffect
        }
        playerMoreLikeThis = runCatching {
            MetaDetailsRepository.withPreferredMoreLikeThis(
                meta = meta,
                fallbackItemId = parentMetaId,
                fallbackItemType = parentMetaType,
            ).moreLikeThis
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
    }

    LaunchedEffect(
        playbackSnapshot.positionMs,
        playbackSnapshot.durationMs,
        playbackSnapshot.isEnded,
        playerMeta?.moreLikeThis,
        playerMoreLikeThis,
        watchedUiState.watchedKeys,
        movieRecommendationDismissedStage,
        playerSettingsUiState.movieRecommendationsEnabled,
    ) {
        if (!isMoviePlayback || !playerSettingsUiState.movieRecommendationsEnabled || movieRecommendationCandidates.isEmpty()) {
            showMovieRecommendationCard = false
            movieRecommendationStage = 0
            return@LaunchedEffect
        }
        val stage = PlayerNextEpisodeRules.movieRecommendationStage(
            positionMs = playbackSnapshot.positionMs,
            durationMs = playbackSnapshot.durationMs,
            isEnded = playbackSnapshot.isEnded,
        )
        if (stage == 0 && movieRecommendationDismissedStage != 0) {
            movieRecommendationDismissedStage = 0
        }
        movieRecommendationStage = stage
        showMovieRecommendationCard = PlayerNextEpisodeRules.movieRecommendationShown(stage, movieRecommendationDismissedStage)
    }

    LaunchedEffect(stillWatchingCountdown != null, playbackSnapshot.isPlaying) {
        onStillWatchingPlaybackChanged(playbackSnapshot.isPlaying)
    }
}

/**
 * Resolves the credits marker of the current item for the tracker, without regard for the skip
 * buttons: a playback that reached the credits is over, whatever the skip settings say. The repository
 * caches the answer, so with skipping on this is the same request the skip button makes, not a second
 * one.
 */
private suspend fun PlayerScreenRuntime.resolveCreditsMarkerIntervals(
    isMovie: Boolean,
    vid: String?,
): List<SkipInterval> {
    if (isMovie) {
        return SkipIntroRepository.getMovieSkipIntervals(
            contentId = parentMetaId,
            videoId = vid,
            requireSkipIntroEnabled = false,
        )
    }
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber
    if (season == null || episode == null || vid == null) return emptyList()
    val imdbFromContent = parentMetaId.takeIf { it.startsWith("tt") }
        ?: (metaUiState.meta ?: playerMeta)
            ?.takeIf { it.id == parentMetaId }
            ?.imdbId
            ?.takeIf { it.startsWith("tt") }
    return when {
        vid.startsWith("mal:") -> SkipIntroRepository.getSkipIntervalsForMal(
            malId = vid.removePrefix("mal:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = false,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
        )
        vid.startsWith("kitsu:") -> SkipIntroRepository.getSkipIntervalsForKitsu(
            kitsuId = vid.removePrefix("kitsu:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = false,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
        )
        else -> SkipIntroRepository.getSkipIntervals(
            imdbId = vid.substringBefore(':').takeIf { it.startsWith("tt") },
            season = season,
            episode = episode,
            requireSkipIntroEnabled = false,
        )
    }
}

private fun PlayerScreenRuntime.buildNowPlayingInfo(): PlayerNowPlayingInfo {
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    return PlayerNowPlayingInfo(
        title = title.ifBlank { activeStreamTitle },
        subtitle = buildNowPlayingSubtitle(
            isEpisode = isEpisode,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
        ),
        artworkUrl = if (isLiveTvPlayback) {
            firstNonBlankUrl(activeLogo, poster, background)
        } else {
            firstNonBlankUrl(poster, background)
        },
    )
}

private fun buildNowPlayingSubtitle(
    isEpisode: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String? {
    if (!isEpisode) return null

    val episodeParts = buildList {
        localizedSeasonEpisodeCode(seasonNumber, episodeNumber)?.let { add(it) }
        episodeTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    return when (episodeParts.size) {
        0 -> null
        1 -> episodeParts.first()
        else -> "${episodeParts[0]} - ${episodeParts[1]}"
    }
}

private fun firstNonBlankUrl(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()

internal fun PlayerScreenRuntime.removeFailedStreamFromCache() {
    val currentVideoId = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = currentVideoId,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.remove(cacheKey)
}

/**
 * Fetches the playing source again from its add-on (re-resolving debrid) and continues from the
 * same position when its link has likely expired:
 * - a link reopened from the reuse-last-link cache, which may have expired since it was saved;
 * - a link with expiring credentials in its URL, which may already be stale when picked from
 *   warmed-up results or may expire during playback.
 * Each failed URL is refreshed at most once.
 */
internal fun PlayerScreenRuntime.tryRefreshExpiredLinkAfterError(message: String?): Boolean {
    if (ServerStreams.isServerSourceId(activeProviderAddonId)) return retryServerSourceAfterError(message)
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (failedUrl.isBlank()) return false
    val fromLinkCache = failedUrl == linkCacheSourceUrl
    if (!fromLinkCache && !failedUrl.hasLikelyExpiringPlaybackCredentials()) return false
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false

    val currentVideoId = activeVideoId ?: return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    linkCacheSourceUrl = null
    removeFailedStreamFromCache()

    val expectedProviderAddonId = activeProviderAddonId
    val expectedProviderName = activeProviderName
    val expectedStreamTitle = activeStreamTitle
    val expectedBingeGroup = currentStreamBingeGroup
    val expectedInfoHash = activeStream?.p2pInfoHash ?: currentStreamInfoHash
    val expectedFilename = activeStream?.behaviorHints?.filename ?: currentStreamFilename
    val type = contentType ?: parentMetaType
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber

    errorMessage = null
    controlsVisible = !playerControlsLocked

    credentialRefreshJob = scope.launch {
        try {
            PlayerStreamsRepository.loadSources(
                type = type,
                parentMetaId = parentMetaId,
                videoId = currentVideoId,
                season = season,
                episode = episode,
                forceRefresh = true,
            )

            var refreshedStream: StreamItem? = null
            var pollCount = 0
            while (pollCount < CREDENTIAL_REFRESH_POLL_COUNT && refreshedStream == null) {
                val state = PlayerStreamsRepository.sourceState.value
                refreshedStream = findCredentialRefreshCandidate(
                    streams = state.inSeasonStreams,
                    failedUrl = failedUrl,
                    expectedProviderAddonId = expectedProviderAddonId,
                    expectedProviderName = expectedProviderName,
                    expectedStreamTitle = expectedStreamTitle,
                    expectedBingeGroup = expectedBingeGroup,
                    expectedInfoHash = expectedInfoHash,
                    expectedFilename = expectedFilename,
                )
                if (
                    refreshedStream != null ||
                    state.emptyStateReason != null ||
                    (!state.isAnyLoading && state.groups.isNotEmpty())
                ) {
                    break
                }
                delay(CREDENTIAL_REFRESH_POLL_INTERVAL_MS)
                pollCount++
            }

            val candidate = refreshedStream
            if (candidate == null) {
                showErrorUnlessSourceFallback(message)
                return@launch
            }
            // Debrid links are always requested anew; a prepared or in-memory one may be the expired link.
            val unresolved = if (candidate.debridResolved) candidate.copy(url = null, debridResolved = false) else candidate
            val stream = when (
                val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                    stream = unresolved,
                    season = season,
                    episode = episode,
                    forceRefresh = true,
                )
            ) {
                is DirectDebridPlayableResult.Success -> resolved.stream
                else -> {
                    showErrorUnlessSourceFallback(message)
                    return@launch
                }
            }

            val refreshedUrl = stream.playableDirectUrl
            if (refreshedUrl.isNullOrBlank() || refreshedUrl == failedUrl) {
                showErrorUnlessSourceFallback(message)
                return@launch
            }

            playReplacementSource(stream, refreshedUrl, currentVideoId)
        } finally {
            PlayerStreamsRepository.stopSourcesLoading()
        }
    }
    return true
}

private fun PlayerScreenRuntime.retryServerSourceAfterError(message: String?): Boolean {
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    val reachedPositionMs = reachedPositionMs()
    errorMessage = null
    credentialRefreshJob = scope.launch {
        val playback = ServerPlayback.fallback(failedUrl)
        if (playback == null) {
            errorMessage = message
            controlsVisible = !playerControlsLocked
            return@launch
        }
        externalSubtitles = playback.subtitles
        activeSourceUrl = playback.url
        activeSourceHeaders = playback.headers
        continueFrom(reachedPositionMs)
    }
    return true
}

internal fun findCredentialRefreshCandidate(
    streams: List<StreamItem>,
    failedUrl: String,
    expectedProviderAddonId: String?,
    expectedProviderName: String,
    expectedStreamTitle: String,
    expectedBingeGroup: String?,
    expectedInfoHash: String? = null,
    expectedFilename: String? = null,
    canResolveDebrid: (StreamItem) -> Boolean = DirectDebridPlaybackResolver::shouldResolveToPlayableStream,
): StreamItem? =
    streams
        .asSequence()
        .mapNotNull { stream ->
            val hasFreshUrl = stream.playableDirectUrl?.let { it.isNotBlank() && it != failedUrl } == true
            if (!hasFreshUrl && !stream.debridResolved && !canResolveDebrid(stream)) return@mapNotNull null
            val providerMatches = if (!expectedProviderAddonId.isNullOrBlank()) {
                stream.addonId == expectedProviderAddonId
            } else {
                stream.addonName == expectedProviderName
            }
            if (!providerMatches) return@mapNotNull null

            var score = 100
            if (!expectedInfoHash.isNullOrBlank() && stream.p2pInfoHash.equals(expectedInfoHash, ignoreCase = true)) {
                score += 60
            }
            if (stream.streamLabel == expectedStreamTitle) score += 40
            if (!expectedFilename.isNullOrBlank() && stream.behaviorHints.filename == expectedFilename) score += 30
            if (!expectedBingeGroup.isNullOrBlank() && stream.behaviorHints.bingeGroup == expectedBingeGroup) {
                score += 20
            }
            if (stream.playableDirectUrl?.hasLikelyExpiringPlaybackCredentials() == true) score += 5
            score to stream
        }
        .maxByOrNull { (score, _) -> score }
        ?.second

internal fun PlayerScreenRuntime.isControllerOnActivePlayback(
    controllerSourceUrl: String? = playerControllerSourceUrl,
): Boolean =
    controllerSourceUrl != null && (
        controllerSourceUrl == activeSourceUrl ||
            controllerSourceUrl == activePlaybackSourceUrl ||
            controllerSourceUrl == p2pResolvedSourceUrl
        )

private const val CREDENTIAL_REFRESH_POLL_COUNT = 30
private const val CREDENTIAL_REFRESH_POLL_INTERVAL_MS = 500L

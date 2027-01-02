package com.nuvio.app

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import com.nuvio.app.core.ui.background.AppBackgroundRepository
import com.nuvio.app.core.ui.background.OpaqueAppSurfaces
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import com.nuvio.app.core.ui.AccentMotion
import com.nuvio.app.features.simkl.SimklSyncRepository
import com.nuvio.app.features.simkl.SimklMutationRepository
import com.nuvio.app.features.simkl.activeRewatchSessionId
import com.nuvio.app.features.simkl.mediaReference
import com.nuvio.app.core.ui.LocalPosterClickAnchor
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.collectMappedAsState
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.navigation.PosterNavigationState
import com.nuvio.app.navigation.posterNavigationEntry
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.memory.PlaybackActivity
import com.nuvio.app.fork.ForkAppHooks
import com.nuvio.app.fork.ForkLibraryHooks
import com.nuvio.app.core.memory.PlaybackDiagnostics
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.DeviceSessionRegistration
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.deeplink.AppDeepLink
import com.nuvio.app.core.deeplink.AppDeepLinkRepository
import com.nuvio.app.core.deeplink.buildDownloadsDeepLinkUrl
import com.nuvio.app.features.downloads.ForkAddLinkRequests
import com.nuvio.app.features.downloads.ForkShareLink
import com.nuvio.app.features.downloads.ForkShareLinkChooser
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.poster.playbackBackground
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.core.sync.SyncManager
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.DisintegrationRequestController
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioCardDepthSurface
import com.nuvio.app.core.ui.NuvioContinueWatchingActionSheet
import com.nuvio.app.core.ui.NuvioFloatingPrompt
import com.nuvio.app.core.ui.NuvioPosterZoomActionOverlay
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioToastHost
import com.nuvio.app.features.browser.BrowserPlayRequests
import com.nuvio.app.features.browser.ForkWebTitle
import com.nuvio.app.features.browser.WebLinkSettings
import com.nuvio.app.features.browser.openStreamWebLink
import com.nuvio.app.features.webresolver.WebResolverHost
import com.nuvio.app.core.ui.PosterZoomAnchor
import com.nuvio.app.core.ui.PosterZoomAnchorHolder
import com.nuvio.app.core.ui.PosterZoomOverlayAction
import com.nuvio.app.core.ui.PosterZoomOverlayExitAnimation
import com.nuvio.app.core.ui.TrackingListPickerDialog
import com.nuvio.app.core.ui.localizedContinueWatchingSubtitle
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.platformExitApp
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.isWaitingForFirstEnabledManifest
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.cloud.CloudLibraryFile
import com.nuvio.app.features.cloud.CloudLibraryItem
import com.nuvio.app.features.cloud.CloudLibraryPlaybackResult
import com.nuvio.app.features.cloud.CloudLibraryPlaybackTargetLookupResult
import com.nuvio.app.features.cloud.CloudLibraryRepository
import com.nuvio.app.features.cloud.cloudLibraryDisplayArtworkUrl
import com.nuvio.app.features.rclone.RcloneExternal
import com.nuvio.app.features.rclone.RcloneLibrary
import com.nuvio.app.features.rclone.RcloneSettingsFocus
import com.nuvio.app.features.rclone.RclonePaths
import com.nuvio.app.features.cloud.playbackVideoId
import com.nuvio.app.features.cloud.providerPosterUrl
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.downloads.BatchDownloadCoordinator
import com.nuvio.app.features.downloads.batchTargetFor
import com.nuvio.app.features.streams.StreamPick
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.GrowingLocalFiles
import com.nuvio.app.features.archive.ArchivePlayGate
import com.nuvio.app.features.archive.ArchivePrompt
import com.nuvio.app.features.archive.ArchivePromptHost
import com.nuvio.app.features.archive.pick.ArchiveBrowse
import com.nuvio.app.features.archive.pick.ArchiveBrowseHost
import com.nuvio.app.features.archive.pick.ArchivePeekHost
import com.nuvio.app.features.archive.ArchivePrompts
import com.nuvio.app.features.downloads.StreamingPriority
import com.nuvio.app.features.downloads.findPartialPlayableDownload
import com.nuvio.app.features.downloads.localPartialSource
import com.nuvio.app.features.downloads.playsFromSourceInBackgroundSession
import com.nuvio.app.features.downloads.offlineProviderName
import com.nuvio.app.features.downloads.offlineStreamTitle
import com.nuvio.app.features.home.ContinueWatchingRewatchMarks
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.buildAddonCatalogRefreshSignature
import com.nuvio.app.features.home.buildHomeCatalogDefinitions
import com.nuvio.app.features.home.isRewatchRunCard
import com.nuvio.app.features.home.opensDetails
import com.nuvio.app.features.home.components.shouldBlurContinueWatchingArtwork
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.library.LibraryPlaySheet
import com.nuvio.app.features.library.LibraryMembershipLookup
import com.nuvio.app.features.library.LocalLibraryMembershipLookup
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.LibrarySection
import com.nuvio.app.features.library.rememberLibrarySectionTitleResolver
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.library.LibraryStatusAutomation
import com.nuvio.app.features.library.PendingTrackingMembershipRemoval
import com.nuvio.app.features.library.TrackingMembershipRemovalConfirmationHost
import com.nuvio.app.features.library.executeTrackingMembershipOperation
import com.nuvio.app.features.library.librarySectionItemKey
import com.nuvio.app.features.library.showTrackingMembershipRewriteFeedback
import com.nuvio.app.features.library.toLibraryItem
import com.nuvio.app.features.library.toggleLibraryWithFeedback
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.livetv.LiveTvChannel
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.livetv.LiveTvVodPlayback
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.party.PartyEvent
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.party.PartyScreen
import com.nuvio.app.features.party.PartySync
import com.nuvio.app.features.party.partyMediaKey
import com.nuvio.app.features.player.ExternalPlayerIntentResult
import com.nuvio.app.features.player.externalPlaybackSession
import com.nuvio.app.features.player.infusePlaybackCallbacks
import com.nuvio.app.features.player.recordExternalPlaybackProgress
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.player.PlayerLaunchStore
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SubtitleLanguageOption
import com.nuvio.app.features.player.prepareExternalPlayerLaunch
import com.nuvio.app.features.player.withRuntimeResolvedResume
import com.nuvio.app.features.player.HostedPlayerRoutePlaceholder
import com.nuvio.app.features.player.LockPlayerToLandscape
import com.nuvio.app.features.player.MiniPlayerController
import com.nuvio.app.features.player.MiniPlayerHost
import com.nuvio.app.features.player.HidePlayerSystemBars
import com.nuvio.app.features.player.rememberExternalPlayerLauncher
import com.nuvio.app.features.profiles.ProfileEditScreen
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.core.ui.LocalNuvioBottomNavigationOverlayPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import com.nuvio.app.features.settings.AccountSettingsScreen
import com.nuvio.app.features.settings.SettingsPage
import com.nuvio.app.features.settings.AddonsSettingsScreen
import com.nuvio.app.features.settings.ContinueWatchingSettingsScreen
import com.nuvio.app.features.settings.DownloadLocationPicker
import com.nuvio.app.features.settings.DownloadsSettingsScreen
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import com.nuvio.app.features.settings.HomescreenSettingsScreen
import com.nuvio.app.features.settings.CatalogsSettingsScreen
import com.nuvio.app.features.settings.LicensesAttributionsSettingsScreen
import com.nuvio.app.features.settings.MetaScreenSettingsScreen
import com.nuvio.app.features.settings.PluginsSettingsScreen
import com.nuvio.app.features.settings.PluginProviderTestScreen
import com.nuvio.app.features.plugins.PluginProviderTestNavigator
import com.nuvio.app.features.settings.SupportersContributorsSettingsScreen
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.whatsnew.WhatsNewSettingsScreen
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamLaunch
import com.nuvio.app.features.streams.PlaybackAvailability
import com.nuvio.app.features.streams.rememberPlaybackAvailability
import com.nuvio.app.features.streams.StreamLaunchStore
import com.nuvio.app.features.streams.StreamsRepository
import com.nuvio.app.features.tracking.RewatchPromptHost
import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingMembershipApplyResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.providerId
import com.nuvio.app.features.tracking.toggleTrackingLibraryMembership
import com.nuvio.app.features.updater.AppUpdaterHost
import com.nuvio.app.features.updater.AppUpdaterPlatform
import com.nuvio.app.features.updater.rememberAppUpdaterController
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watching.application.WatchingActions
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.features.watching.application.canMarkWatched
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.ResumePromptRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import com.nuvio.app.features.watchprogress.continueWatchingItemKey
import com.nuvio.app.features.watchprogress.nextUpDismissKey
import com.nuvio.app.features.watchprogress.toContinueWatchingItem
import com.nuvio.app.navigation.*
import com.nuvio.app.core.ui.glass.nuvioBackdropSource
import com.nuvio.app.core.ui.glass.rememberNuvioBackdrop
import com.nuvio.app.features.servers.ServerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun MainAppContent(
    initialRoute: AppRoute = TabsRoute,
    showLaunchOverlay: Boolean = true,
    onRootContentReady: ((Boolean) -> Unit)? = null,
    onSwitchProfile: () -> Unit = {},
) {
        val navBackStack = rememberNavBackStack(navigationSavedStateConfiguration, initialRoute)
        val posterNavigation = remember { PosterNavigationState() }
        val posterTransitionEnabled by remember {
            MetaScreenSettingsRepository.ensureLoaded()
            MetaScreenSettingsRepository.uiState
        }.collectMappedAsState { it.posterTransitionEnabled }
        val posterNavigationEnabled = supportsPosterNavigationMotion && posterTransitionEnabled
        val routeDisposalDecorator = remember {
            RouteDisposalNavEntryDecorator<NavKey> { key ->
                if (key is AppRoute) disposeRouteResources(key)
            }
        }
        val navController = remember(navBackStack, posterNavigationEnabled) {
            NuvioNavigator(
                backStack = navBackStack,
                onLocalNavigate = if (posterNavigationEnabled) posterNavigation::navigate else null,
                onLocalPop = if (posterNavigationEnabled) posterNavigation::clear else null,
            )
        }
        val appUpdaterController = rememberAppUpdaterController()
        RewatchPromptHost()
        val hapticFeedback = LocalHapticFeedback.current
        val focusManager = LocalFocusManager.current
        val uriHandler = LocalUriHandler.current
        val coroutineScope = rememberCoroutineScope()
        var selectedTab by rememberSaveable { mutableStateOf(AppScreenTab.Home) }
        var searchFocusRequestCount by remember { mutableStateOf(0) }
        val homeScrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
        val searchScrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
        val searchListState = rememberLazyListState()
        val libraryScrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
        val liveTvScrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
        val settingsRootActionRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
        val currentRoute = navBackStack.lastOrNull() as? AppRoute
        LaunchedEffect(currentRoute, posterNavigationEnabled) {
            val request = posterNavigation.active
            if (!posterNavigationEnabled || (request != null && currentRoute != request.to)) posterNavigation.clear()
        }
        LaunchedEffect(posterNavigation.active?.to) {
            posterNavigation.active?.to?.let { route ->
                MetaDetailsRepository.load(route.type, route.id)
            }
        }
        DisposableEffect(posterNavigation) {
            onDispose { posterNavigation.clear() }
        }
        var showExitConfirmation by rememberSaveable { mutableStateOf(false) }
        var selectedPosterActionTarget by remember { mutableStateOf<PosterActionTarget?>(null) }
        var libraryPlayChoice by remember { mutableStateOf<Pair<LibraryItem, DownloadItem>?>(null) }
        var selectedPosterAnchor by remember { mutableStateOf<PosterZoomAnchor?>(null) }
        val posterOverlayBackdrop = rememberNuvioBackdrop()
        var selectedContinueWatchingForActions by remember { mutableStateOf<ContinueWatchingItem?>(null) }
        var selectedContinueWatchingZoomAnchor by remember { mutableStateOf<PosterZoomAnchor?>(null) }
        val libraryDisintegrationRequests = remember { DisintegrationRequestController<String>() }
        val continueWatchingDisintegrationRequests = remember { DisintegrationRequestController<String>() }
        var requestedSettingsPageName by rememberSaveable { mutableStateOf<String?>(null) }
        var showLibraryListPicker by remember { mutableStateOf(false) }
        var pickerItem by remember { mutableStateOf<LibraryItem?>(null) }
        var pickerTitle by remember { mutableStateOf("") }
        var pickerTabs by remember { mutableStateOf<List<TrackingLibraryTab>>(emptyList()) }
        var pickerMembership by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
        var pickerPending by remember { mutableStateOf(false) }
        var pickerError by remember { mutableStateOf<String?>(null) }
        var pendingTrackingRemoval by remember { mutableStateOf<PendingTrackingMembershipRemoval?>(null) }
        val trackingListsUpdateFailedMessage = stringResource(Res.string.tracking_lists_update_failed)
        remember {
            AddonRepository.initialize()
            if (AppFeaturePolicy.pluginsEnabled) {
                PluginRepository.initialize()
            }
        }
        val librarySourceMode by remember {
            LibraryRepository.ensureLoaded()
            LibraryRepository.uiState
        }.collectMappedAsState { it.sourceMode }
        val showLiveTvInNavigation by remember {
            LiveTvRepository.ensureLoaded()
            LiveTvRepository.uiState
        }.collectMappedAsState { it.showInNavigation }
        val showLibraryBadge by remember {
            PosterCardStyleRepository.ensureLoaded()
            PosterCardStyleRepository.uiState
        }.collectMappedAsState { it.showLibraryBadge }
        // fork:perf:library-badge-collect - collect only badge-relevant library data, and only when the badge is on
        val libraryBadgeKey by remember(showLibraryBadge) {
            if (showLibraryBadge) {
                LibraryRepository.uiState
                    .map { it.items to it.sections }
                    .distinctUntilChanged()
            } else {
                flowOf(null)
            }
        }.collectAsStateWithLifecycle(
            initialValue = if (showLibraryBadge) LibraryRepository.uiState.value.let { it.items to it.sections } else null,
        )
        val libraryMembershipLookup = remember(libraryBadgeKey, showLibraryBadge) {
            if (showLibraryBadge) LibraryRepository.membershipLookup() else LibraryMembershipLookup.NONE
        }
        val authState by AuthRepository.state.collectAsStateWithLifecycle()
        val openPosterActions: (PosterActionTarget) -> Unit = { target ->
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            focusManager.clearFocus(force = true)
            selectedPosterAnchor = PosterZoomAnchorHolder.consume()
            coroutineScope.launch {
                withFrameNanos { }
                selectedPosterActionTarget = target
            }
        }
        val launchOverlayProfile by ProfileRepository.state.collectMappedAsState { state ->
            state.activeProfile ?: state.profiles.firstOrNull()
        }
        val activeProfileIndex by ProfileRepository.state.collectMappedAsState { it.activeProfile?.profileIndex }
    val playerSettingsUiState by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    var visiblePlayerEntries by remember { mutableIntStateOf(0) }
    // The floating mini player needs one Compose root that owns every route; both platforms now have one.
    val miniPlayerHostEnabled = playerSettingsUiState.miniPlayerEnabled
    val topPlayerRoute = currentRoute as? PlayerRoute
    val hostedPlayerRoute = MiniPlayerController.hostedRoute(topPlayerRoute, miniPlayerHostEnabled)
    var streamLandscapeLoadingVisible by remember(currentRoute) { mutableStateOf(false) }
    val playerOpen = currentRoute is PlayerRoute || visiblePlayerEntries > 0 || streamLandscapeLoadingVisible
    LaunchedEffect(playerOpen) { AccentMotion.playerOpen = playerOpen }
    // A browser hidden for playback comes back once the player route is left.
    val playerRouteOnTop = currentRoute is PlayerRoute
    // A minimized player is still playing above the app: the browser stays out of its way until it is closed.
    val playerHeld = playerRouteOnTop || hostedPlayerRoute != null
    LaunchedEffect(playerHeld) { WebResolverHost.onPlayerRouteChanged(playerHeld) }
    if (playerOpen) {
        LockPlayerToLandscape()
        HidePlayerSystemBars()
    }
    val p2pSettingsUiState by remember {
        P2pSettingsRepository.ensureLoaded()
        P2pSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedUiState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val completedDownloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectMappedAsState { it.completedItems }
    val networkCondition by NetworkStatusRepository.uiState.collectMappedAsState { it.condition }
    val playbackAvailability = rememberPlaybackAvailability()
    val playbackUnavailableMessage = stringResource(Res.string.playback_unavailable_message)
    val downloadedProviderLabel = stringResource(Res.string.provider_downloaded)
    val localCopyUnavailableMessage = stringResource(Res.string.downloads_local_copy_unavailable)
    var folderAccessPromptVisible by remember { mutableStateOf(false) }
    var folderPickerVisible by remember { mutableStateOf(false) }
    val externalPlayerNotConfiguredText = stringResource(Res.string.external_player_not_configured)
    val externalPlayerUnavailableText = stringResource(Res.string.external_player_unavailable)
    val externalPlayerFailedText = stringResource(Res.string.external_player_failed)
    val failedOpenBrowserText = stringResource(Res.string.settings_trakt_failed_open_browser)
    val cloudLibraryPlayFailedText = stringResource(Res.string.cloud_library_play_failed)
    val cloudLibraryPlayDisabledText = stringResource(Res.string.cloud_library_play_disabled)
    val cloudLibraryPlayNotConnectedText = stringResource(Res.string.cloud_library_play_not_connected)
    val homescreenSettingsTitle = stringResource(Res.string.compose_settings_page_homescreen)
    val catalogsSettingsTitle = stringResource(Res.string.compose_settings_page_catalogs)
    val metaScreenSettingsTitle = stringResource(Res.string.compose_settings_page_meta_screen)
    val continueWatchingSettingsTitle = stringResource(Res.string.compose_settings_page_continue_watching)
    val debridSettingsTitle = stringResource(Res.string.compose_settings_page_debrid)
    val downloadsTitle = stringResource(Res.string.compose_settings_root_downloads_title)
    val calendarTitle = stringResource(Res.string.calendar_title)
    val addonsSettingsTitle = stringResource(Res.string.compose_settings_page_addons)
    val pluginsSettingsTitle = stringResource(Res.string.compose_settings_page_plugins)
    val pluginProviderTestTitle = stringResource(Res.string.plugin_test_title)
    DisposableEffect(navController, pluginProviderTestTitle) {
        val openProviderTest: (String?) -> Unit = { scraperId ->
            if (AppFeaturePolicy.pluginsEnabled) {
                navController.navigate(PluginProviderTestRoute(pluginProviderTestTitle, scraperId))
            }
        }
        PluginProviderTestNavigator.register(openProviderTest)
        onDispose { PluginProviderTestNavigator.unregister(openProviderTest) }
    }
    val accountSettingsTitle = stringResource(Res.string.compose_settings_page_account)
    val editProfileTitle = stringResource(Res.string.profile_edit_edit_title)
    val pushEditProfile: () -> Unit = { navController.navigate(ProfileEditRoute(editProfileTitle)) }
    val supportersSettingsTitle = stringResource(Res.string.compose_settings_page_supporters_contributors)
    val licensesSettingsTitle = stringResource(Res.string.compose_settings_page_licenses_attributions)
    val whatsNewSettingsTitle = stringResource(Res.string.compose_settings_page_whats_new)
    val collectionsTitle = stringResource(Res.string.collections_header)
    val newCollectionTitle = stringResource(Res.string.collections_new)
    val detailsFallbackTitle = stringResource(Res.string.meta_section_details_title)
    val watchPartyTitle = stringResource(Res.string.party_title)
    val isRemoteLibrarySource = librarySourceMode != LibrarySourceMode.LOCAL
    var initialHomeReady by rememberSaveable { mutableStateOf(false) }
    var offlineLaunchRouteHandled by rememberSaveable { mutableStateOf(false) }
    var networkToastBaselineReady by rememberSaveable { mutableStateOf(false) }
    var lastNetworkToastCondition by rememberSaveable { mutableStateOf(NetworkCondition.Unknown.name) }
    var watchSourceReconnectPending by remember { mutableStateOf(false) }
    val serversRevision by remember {
        ServerRepository.ensureLoaded()
        ServerRepository.uiState
    }.collectMappedAsState { it.revision }

    // The "New in your Cloud" row bumps its revision when its content changes. The value at start changes nothing (it equals
    // the initial one, and the first Home refresh below already reads it); later bumps are debounced, so a start or an index run never refreshes Home twice.
    var rcloneRecentRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        com.nuvio.app.features.rclone.RcloneRecent.start()
        com.nuvio.app.features.rclone.RcloneRecent.revision
            .debounce(1_500L)
            .collect { rcloneRecentRevision = it }
    }

    LaunchedEffect(serversRevision, rcloneRecentRevision) {
        AddonRepository.uiState
            .map { state -> buildAddonCatalogRefreshSignature(state.addons) }
            .distinctUntilChanged()
            .collectLatest {
                val enabledAddons = AddonRepository.uiState.value.addons.enabledAddons()
                if (enabledAddons.isWaitingForFirstEnabledManifest()) return@collectLatest
                PlaybackActivity.awaitIdle()
                val definitions = withContext(Dispatchers.Default) {
                    buildHomeCatalogDefinitions(enabledAddons)
                }
                HomeCatalogSettingsRepository.syncCatalogs(enabledAddons, definitions)
                HomeRepository.refresh(enabledAddons, definitions = definitions)
            }
    }

    LaunchedEffect(Unit) {
        NetworkStatusRepository.uiState
            .map { it.isOnline }
            .distinctUntilChanged()
            .collect { online -> if (online) AddonRepository.refreshStale() }
    }

    fun activateTab(tab: AppScreenTab) {
        val destination = if (tab == AppScreenTab.LiveTv && !showLiveTvInNavigation) {
            AppScreenTab.Home
        } else {
            tab
        }
        selectedTab = destination
    }

    fun handleRootTabClick(tab: AppScreenTab) {
        if (selectedTab != tab) {
            activateTab(tab)
            return
        }

        when (tab) {
            AppScreenTab.Home -> homeScrollToTopRequests.tryEmit(Unit)
            AppScreenTab.Search -> {
                searchFocusRequestCount++
                searchScrollToTopRequests.tryEmit(Unit)
            }
            AppScreenTab.Library -> libraryScrollToTopRequests.tryEmit(Unit)
            AppScreenTab.LiveTv -> liveTvScrollToTopRequests.tryEmit(Unit)
            AppScreenTab.Settings -> settingsRootActionRequests.tryEmit(Unit)
        }
    }

    LaunchedEffect(showLiveTvInNavigation, selectedTab) {
        if (!showLiveTvInNavigation && selectedTab == AppScreenTab.LiveTv) {
            activateTab(AppScreenTab.Home)
        }
    }

    // Home can stay composed underneath other screens/tabs for state preservation, so it isn't a
    // reliable place to detect "the user navigated away" — it may not even be recomposing while
    // hidden. This effect lives at the app-shell root, which is always active, and stops the hero
    // trailer the instant Home is no longer the visible tab/route, regardless of Home's own state.
    LaunchedEffect(selectedTab) {
        if (selectedTab != AppScreenTab.Search) {
            searchFocusRequestCount = 0
        }
    }

    LaunchedEffect(selectedTab, currentRoute) {
        if (selectedTab != AppScreenTab.Home || currentRoute !is TabsRoute) {
            ForkAppHooks.stopHeroTrailer() // fork:app:hero-trailer
        }
    }

    var profileSwitchLoading by remember { mutableStateOf(false) }

    val onNavigationProfileSelected: (NuvioProfile) -> Unit = { profile ->
        if (profile.profileIndex != ProfileRepository.state.value.activeProfile?.profileIndex) {
            profileSwitchLoading = true
            activateTab(AppScreenTab.Home)
            ProfileRepository.selectProfile(profile.profileIndex)
            SyncManager.pullAllForProfile(profile.profileIndex)
        }
    }

    fun selectTabFromSettingsRoute(tab: AppScreenTab) {
        while (navController.currentRoute !is TabsRoute && navController.popBackStack()) Unit
        activateTab(tab)
    }


    val rootContentReady = initialHomeReady && !profileSwitchLoading
    val launchOverlayVisible = showLaunchOverlay && !rootContentReady
    val launchOverlayState = remember(showLaunchOverlay) {
        MutableTransitionState(
            launchOverlayVisible,
        )
    }
    launchOverlayState.targetState = launchOverlayVisible

    LaunchedEffect(rootContentReady, onRootContentReady) {
        onRootContentReady?.invoke(rootContentReady)
    }

    LaunchedEffect(Unit) {
        InAppLogger.info("App/Runtime", "Starting main app runtime services")
        PlaybackDiagnostics.reportPreviousSession()
        NetworkStatusRepository.ensureStarted()
        LibraryStatusAutomation.ensureStarted()
        EpisodeReleaseNotificationsRepository.refreshAsync()
        // Safety-net timeout only: the real signal is onInitialHomeContentRendered below, which
        // flips initialHomeReady as soon as the first catalog section renders (often well under
        // 5s) so it always wins the race on its own. This just bounds how long a user can get
        // stuck on the loading screen if catalogs never resolve (e.g. every addon manifest fails).
        kotlinx.coroutines.delay(5_000)
        if (!initialHomeReady) {
            initialHomeReady = true
            InAppLogger.info("App/Runtime", "Initial home ready (fallback timeout, catalogs still loading)")
        }
    }

    LaunchedEffect(networkCondition) {
        val condition = networkCondition
        if (!networkToastBaselineReady) {
            networkToastBaselineReady = true
            lastNetworkToastCondition = condition.name
            return@LaunchedEffect
        }

        val previousConditionName = lastNetworkToastCondition
        if (previousConditionName == condition.name) return@LaunchedEffect
        InAppLogger.info("Network/Status", "condition changed $previousConditionName -> ${condition.name}")

        when (condition) {
            NetworkCondition.NoInternet -> {
                NuvioToastController.show(getString(Res.string.network_no_internet_connection))
            }

            NetworkCondition.ServersUnreachable -> {
                NuvioToastController.show(getString(Res.string.network_cannot_reach_servers))
            }

            NetworkCondition.Online -> {
                if (
                    previousConditionName == NetworkCondition.NoInternet.name ||
                    previousConditionName == NetworkCondition.ServersUnreachable.name
                ) {
                    MemberAccessRepository.refresh()
                    NuvioToastController.show(getString(Res.string.network_back_online))
                }
            }

            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> Unit
        }

        lastNetworkToastCondition = condition.name
    }

    LaunchedEffect(
        networkCondition,
        (authState as? AuthState.Authenticated)?.userId,
        activeProfileIndex,
    ) {
        when (networkCondition) {
            NetworkCondition.NoInternet,
            NetworkCondition.ServersUnreachable,
            -> {
                if (!watchSourceReconnectPending) {
                    InAppLogger.warn("Network/Status", "watch source reconnect pending condition=${networkCondition.name}")
                }
                watchSourceReconnectPending = true
            }

            NetworkCondition.Online -> {
                if (!watchSourceReconnectPending) return@LaunchedEffect

                val profileId = activeProfileIndex
                    ?: ProfileRepository.activeProfileId
                val authenticatedState = authState as? AuthState.Authenticated
                if (authenticatedState != null && !authenticatedState.isAnonymous) {
                    InAppLogger.info("Sync/Foreground", "network restored: requesting foreground pull profile=$profileId")
                    SyncManager.requestForegroundPull(profileId = profileId)
                    watchSourceReconnectPending = false
                } else {
                    InAppLogger.info("Sync/WatchProgress", "network restored: refreshing active watch source profile=$profileId")
                    val result = WatchProgressSourceCoordinator.refreshActiveSource(
                        profileId = profileId,
                        force = true,
                    )
                    if (result.succeeded) {
                        InAppLogger.info("Sync/WatchProgress", "active watch source refreshed profile=$profileId")
                        watchSourceReconnectPending = false
                    } else {
                        InAppLogger.warn("Sync/WatchProgress", "active watch source refresh failed profile=$profileId")
                    }
                }
            }

            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> Unit
        }
    }

    LaunchedEffect(
        initialHomeReady,
        offlineLaunchRouteHandled,
        networkCondition,
        completedDownloads,
    ) {
        if (!initialHomeReady || offlineLaunchRouteHandled) return@LaunchedEffect

        when (networkCondition) {
            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> return@LaunchedEffect

            NetworkCondition.Online -> {
                offlineLaunchRouteHandled = true
            }

            NetworkCondition.NoInternet,
            NetworkCondition.ServersUnreachable,
            -> {
                offlineLaunchRouteHandled = true
                val hasPlayableDownload = completedDownloads.any {
                    DownloadsRepository.playableLocalFileUri(it) != null
                }
                if (hasPlayableDownload) {
                    activateTab(AppScreenTab.Library)
                    navController.navigate(DownloadsRoute(downloadsTitle)) {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    LaunchedEffect(authState, activeProfileIndex) {
        val authenticatedState = authState as? AuthState.Authenticated
        val activeProfileId = activeProfileIndex
        val syncProfileId = activeProfileId?.takeIf {
            authenticatedState != null && !authenticatedState.isAnonymous
        }
        syncProfileId?.let { profileId ->
            InAppLogger.info("Sync/Foreground", "initial pull profile=$profileId")
            SyncManager.pullAllForProfile(profileId)
        }
        try {
            AppForegroundMonitor.events().collect { visibility ->
                when (visibility) {
                    AppVisibility.Foreground -> {
                        InAppLogger.debug("App/Foreground", "foreground event: refreshing network status")
                        UsenetRepository.onAppForegrounded()
                        com.nuvio.app.features.settings.resumeProfileInsightTitleFacts()
                        NetworkStatusRepository.requestForegroundRefresh()
                        AddonRepository.refreshStale()
                        DeviceSessionRegistration.registerIfAuthenticated()
                        MemberAccessRepository.refreshIfStale()
                        if (syncProfileId != null) {
                            SyncManager.startPeriodicNuvioSyncPull(syncProfileId)
                            InAppLogger.debug("Sync/Foreground", "foreground pull requested profile=$syncProfileId")
                            SyncManager.requestForegroundPull(syncProfileId)
                        } else {
                            SyncManager.stopPeriodicNuvioSyncPull()
                        }
                    }
                    AppVisibility.Background -> {
                        UsenetRepository.onAppBackgrounded()
                        SyncManager.stopPeriodicNuvioSyncPull()
                        WatchProgressRepository.flushPendingWrites()
                    }
                }
            }
        } finally {
            SyncManager.stopPeriodicNuvioSyncPull()
        }
    }
    var resumePromptItem by remember { mutableStateOf<ContinueWatchingItem?>(null) }
    var lastExternalPlayerLaunch by remember { mutableStateOf<PlayerLaunch?>(null) }
    var lastExternalContentEndSeconds by remember { mutableStateOf<Double?>(null) }
    val activePlaybackProfileId = activeProfileIndex ?: ProfileRepository.activeProfileId
    val launchExternalPlayer = rememberExternalPlayerLauncher { result ->
        // Back from the external player: nothing plays its Usenet session any more.
        UsenetPlayback.release(lastExternalPlayerLaunch?.sourceUrl)
        if (result != null) {
            val fallbackSession = lastExternalPlayerLaunch?.externalPlaybackSession()
            coroutineScope.launch {
                recordExternalPlaybackProgress(
                    result = result,
                    fallbackSession = fallbackSession,
                    startPositionMs = result.startPositionMs.takeIf { it > 0L }
                        ?: lastExternalPlayerLaunch?.initialPositionMs
                        ?: 0L,
                    contentEndSeconds = result.contentEndSeconds ?: lastExternalContentEndSeconds,
                )
                result.callbackId?.let(infusePlaybackCallbacks::consume)
            }
        }
    }
    val continueWatchingPreferencesUiState by remember {
        ContinueWatchingPreferencesRepository.ensureLoaded()
        ContinueWatchingPreferencesRepository.uiState
    }.collectAsStateWithLifecycle()
    val showResumePromptOnLaunch by ContinueWatchingPreferencesRepository.uiState.collectMappedAsState {
        it.showResumePromptOnLaunch
    }

    LaunchedEffect(
        initialHomeReady,
        profileSwitchLoading,
        activeProfileIndex,
        showResumePromptOnLaunch,
    ) {
        if (!initialHomeReady || profileSwitchLoading) return@LaunchedEffect
        if (resumePromptItem != null) return@LaunchedEffect
        if (currentRoute is StreamRoute || currentRoute is PlayerRoute || currentRoute is PartyRoute) return@LaunchedEffect
        if (showResumePromptOnLaunch) {
            resumePromptItem = ResumePromptRepository.consumeResumePrompt()
        }
    }

    LaunchedEffect(currentRoute) {
        val inPlaybackFlow = currentRoute is StreamRoute || currentRoute is PlayerRoute || currentRoute is PartyRoute
        if (inPlaybackFlow) {
            resumePromptItem = null
        }
    }

        LaunchedEffect(navController) {
            AppDeepLinkRepository.pendingDeepLink.collectLatest { deepLink ->
                when (deepLink) {
                    is AppDeepLink.Meta -> {
                        InAppLogger.info("App/DeepLink", "meta type=${deepLink.type} id=${deepLink.id}")
                        activateTab(AppScreenTab.Home)
                        val fetchedTitle: String? = try {
                            MetaDetailsRepository.fetch(deepLink.type, deepLink.id)?.name
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                        val routeTitle = fetchedTitle.orEmpty().ifBlank { detailsFallbackTitle }
                        navController.navigate(
                            DetailRoute(
                                type = deepLink.type,
                                id = deepLink.id,
                                title = routeTitle,
                            )
                        ) {
                            launchSingleTop = true
                        }
                        InAppLogger.info("App/DeepLink", "meta consumed type=${deepLink.type} id=${deepLink.id} title=$routeTitle")
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    is AppDeepLink.AddonInstall -> {
                        InAppLogger.info("App/DeepLink", "addon install url=${InAppLogger.redactUrl(deepLink.manifestUrl)}")
                        activateTab(AppScreenTab.Settings)
                        navController.navigate(AddonsSettingsRoute(addonsSettingsTitle)) {
                            launchSingleTop = true
                        }
                        AddonRepository.initialize()
                        // Links can come from any app or web page, so the user confirms before anything installs.
                        AddonRepository.requestDeepLinkInstall(deepLink.manifestUrl)
                        InAppLogger.info("App/DeepLink", "addon install awaiting confirmation")
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    AppDeepLink.Downloads -> {
                        InAppLogger.info("App/DeepLink", "downloads")
                        // The in-app browser is drawn above everything; it would hide the Downloads screen.
                        WebResolverHost.closeBrowser()
                        activateTab(AppScreenTab.Library)
                        navController.navigate(DownloadsRoute(downloadsTitle)) {
                            launchSingleTop = true
                        }
                        InAppLogger.info("App/DeepLink", "downloads consumed")
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    is AppDeepLink.Browse -> {
                        InAppLogger.info("App/DeepLink", "browse")
                        WebResolverHost.openBrowser(deepLink.url)
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    is AppDeepLink.ShareLink -> { // fork:downloads:add-link
                        ForkShareLink.offer(deepLink.url)
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    is AppDeepLink.Party -> {
                        navController.navigate(PartyRoute(code = deepLink.code, title = watchPartyTitle)) {
                            launchSingleTop = true
                        }
                        AppDeepLinkRepository.markConsumed(deepLink)
                    }

                    null -> Unit
                }
            }
        }

        suspend fun openExternalPlayback(launch: PlayerLaunch): Boolean {
            lastExternalPlayerLaunch = launch

            val bingeGroup = launch.bingeGroup
            if (bingeGroup != null && launch.parentMetaId.isNotBlank()) {
                BingeGroupCacheRepository.save(launch.parentMetaId, bingeGroup)
            }

            val baseRequest = withRuntimeResolvedResume(
                request = launch.toExternalPlayerPlaybackRequest(),
                progressFraction = launch.initialProgressFraction,
                metaType = launch.parentMetaType,
                metaId = launch.parentMetaId,
            )
            // These two options are Android-only: the iPhone settings page has no switch for them,
            // so a value synced from an Android device must not change what iOS does.
            val forwardSubtitlesEnabled = !isIos && playerSettingsUiState.externalPlayerForwardSubtitles
            val shouldForwardSubtitles = forwardSubtitlesEnabled &&
                !playerSettingsUiState.preferredSubtitleLanguage.equals(SubtitleLanguageOption.NONE, ignoreCase = true)
            val shouldSendSkipSegments = !isIos && playerSettingsUiState.externalPlayerSendSkipSegments
            if (shouldForwardSubtitles) {
                StreamsRepository.setOverlayVisible(true, getString(Res.string.streams_loading_subtitles))
            } else if (shouldSendSkipSegments) {
                StreamsRepository.setOverlayVisible(true, getString(Res.string.streams_loading_skip_segments))
            }
            // The overlay must go away even if the preparation is cancelled or throws.
            val enrichedRequest = try {
                prepareExternalPlayerLaunch(
                    request = baseRequest,
                    type = launch.contentType ?: launch.parentMetaType,
                    videoId = launch.videoId ?: launch.parentMetaId,
                    contentId = launch.parentMetaId,
                    forwardSubtitles = forwardSubtitlesEnabled,
                    sendSkipSegments = shouldSendSkipSegments,
                    preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
                    secondaryLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
                    subtitleExtras = launch.subtitleExtras,
                    onOverlayMessage = { message -> StreamsRepository.setOverlayVisible(true, message) },
                )
            } finally {
                StreamsRepository.setOverlayVisible(false)
            }
            lastExternalContentEndSeconds = enrichedRequest.contentEndSeconds
            return when (
                val intentResult = ExternalPlayerPlatform.buildIntent(
                    request = RcloneExternal.prepare(enrichedRequest),
                    playerId = playerSettingsUiState.externalPlayerId,
                )
            ) {
                is ExternalPlayerIntentResult.Success -> {
                    val launched = launchExternalPlayer(intentResult)
                    if (!launched) {
                        NuvioToastController.show(externalPlayerFailedText)
                    }
                    launched
                }
                ExternalPlayerIntentResult.NotConfigured -> {
                    NuvioToastController.show(externalPlayerNotConfiguredText)
                    false
                }
                ExternalPlayerIntentResult.Failed -> {
                    NuvioToastController.show(externalPlayerFailedText)
                    false
                }
            }.also { launched ->
                // A Usenet session opened for a player that never started has no owner.
                if (!launched) UsenetPlayback.release(launch.sourceUrl)
            }
        }

        suspend fun openDownloadedItemResolved(item: DownloadItem, sourceUrlOverride: String? = null) {
            val partial = item.takeIf { it.status != DownloadStatus.Completed && !it.extracting }?.let { running ->
                // Read before the switch: afterwards the download is no longer in the background session.
                val inBackgroundSession = running.status == DownloadStatus.Downloading &&
                    DownloadsPlatformDownloader.isBackgroundSessionTransfer(running.id)
                // fork:follow452: a link stays in the background session and plays from its source (nothing is dropped)
                val staysInSession = inBackgroundSession && running.playsFromSourceInBackgroundSession()
                if (running.status == DownloadStatus.Downloading && !staysInSession) DownloadsPlatformDownloader.prepareForLocalPlayback(running.id)
                running.localPartialSource(
                    location = DownloadsPlatformDownloader.partialFileLocation(running.fileName),
                    isRunning = {
                        !staysInSession && DownloadsRepository.uiState.value.items
                            .firstOrNull { it.id == running.id }?.status == DownloadStatus.Downloading
                    },
                    awaitingTransfer = inBackgroundSession && !staysInSession,
                )?.also { local -> local.growing?.let { GrowingLocalFiles.put(local.url, it) } }
            }
            val sourceUrl = sourceUrlOverride ?: partial?.url ?: DownloadsRepository.resolvePlayableUri(item)
            if (sourceUrl == null) {
                if (DownloadsRepository.isFolderAccessLost(item)) folderAccessPromptVisible = true
                else NuvioToastController.show(localCopyUnavailableMessage)
                return
            }
            // A download that is really a zip of one video asks first: extract it, or play it in place.
            if (sourceUrlOverride == null && partial == null) {
                val archive = ArchivePlayGate.inspect(item, sourceUrl)
                if (archive != null) {
                    ArchivePrompts.show(
                        ArchivePrompt(
                            info = archive,
                            onPlayDirect = { url -> coroutineScope.launch { openDownloadedItemResolved(item, url) } },
                            onExtracted = { updated -> coroutineScope.launch { openDownloadedItemResolved(updated) } },
                        ),
                    )
                    return
                }
            }
            // The running download keeps its bandwidth while its own source plays.
            if (partial != null) StreamingPriority.watch(item.id)
            val resumeEntry = item.videoId
                .takeIf { it.isNotBlank() }
                ?.let(WatchProgressRepository::progressForVideo)
                ?.takeIf { it.isResumable }

            val playerLaunch = PlayerLaunch(
                profileId = activePlaybackProfileId,
                title = item.title,
                sourceUrl = sourceUrl,
                sourceHeaders = emptyMap(),
                sourceResponseHeaders = emptyMap(),
                externalSubtitles = DownloadSubtitles.localSubtitles(sourceUrl) + ArchiveBrowse.subtitlesFor(sourceUrl),
                streamType = null,
                logo = item.logo,
                poster = item.poster,
                background = item.background,
                seasonNumber = item.seasonNumber,
                episodeNumber = item.episodeNumber,
                episodeTitle = item.episodeTitle,
                episodeThumbnail = item.episodeThumbnail,
                streamTitle = item.offlineStreamTitle(),
                streamSubtitle = item.streamSubtitle,
                providerName = item.offlineProviderName(downloadedProviderLabel),
                providerAddonId = item.providerAddonId,
                contentType = item.contentType,
                videoId = item.videoId,
                parentMetaId = item.parentMetaId,
                parentMetaType = item.parentMetaType,
                initialPositionMs = resumeEntry?.lastPositionMs?.takeIf { it > 0L } ?: 0L,
                initialProgressFraction = resumeEntry?.progressFraction?.takeIf { it > 0f },
            )
            // An external player cannot read the .part, and its final file does not exist yet.
            if (playerSettingsUiState.externalPlayerEnabled && partial?.growing == null) {
                coroutineScope.launch { openExternalPlayback(playerLaunch) }
                return
            }
            val launchId = PlayerLaunchStore.put(playerLaunch)
            navController.navigate(PlayerRoute(launchId = launchId, title = playerLaunch.title))
        }

        fun openDownloadedItem(item: DownloadItem) {
            coroutineScope.launch { openDownloadedItemResolved(item) }
        }

        // A stream's web link opens in the in-app browser (the default), where its Download button is captured and
        // offered as Play or Download; "Open web links in: External browser" and non-web schemes go to the system.
        fun openExternalStreamUrl(url: String): Boolean = openStreamWebLink(
            url = url,
            target = WebLinkSettings.current(),
            openInBrowser = ForkWebTitle.take().let { title -> { link: String -> WebResolverHost.findDirectLink(link, title) } }, // fork:poster:artwork
            openExternal = { link ->
                val opened = runCatching { uriHandler.openUri(link) }.isSuccess
                if (!opened) {
                    NuvioToastController.show(failedOpenBrowserText)
                }
                opened
            },
        )

        suspend fun launchCloudLibraryFile(
            item: CloudLibraryItem,
            file: CloudLibraryFile,
            resumePositionMs: Long? = null,
            resumeProgressFraction: Float? = null,
            startFromBeginning: Boolean = false,
        ): Boolean {
            return when (
                val resolved = CloudLibraryRepository.resolvePlayback(
                    item = item,
                    file = file,
                )
            ) {
                is CloudLibraryPlaybackResult.Success -> {
                    val playbackTitle = resolved.filename
                        ?.takeIf { it.isNotBlank() }
                        ?: file.name.ifBlank { item.name }
                    val playerLaunch = PlayerLaunch(
                        profileId = activePlaybackProfileId,
                        title = playbackTitle,
                        sourceUrl = resolved.url,
                        streamTitle = playbackTitle,
                        streamSubtitle = item.name.takeIf { it != playbackTitle },
                        providerName = item.providerName,
                        providerAddonId = "cloud:${item.providerId}",
                        poster = item.providerPosterUrl(),
                        contentType = CloudLibraryContentType,
                        videoId = item.playbackVideoId(file),
                        parentMetaId = item.stableKey,
                        parentMetaType = CloudLibraryContentType,
                        initialPositionMs = if (startFromBeginning) 0L else (resumePositionMs ?: 0L),
                        initialProgressFraction = if (startFromBeginning) null else resumeProgressFraction,
                    )
                    if (playerSettingsUiState.externalPlayerEnabled) {
                        openExternalPlayback(playerLaunch)
                        true
                    } else {
                        val launchId = PlayerLaunchStore.put(playerLaunch)
                        navController.navigate(PlayerRoute(launchId = launchId, title = playerLaunch.title))
                        true
                    }
                }

                else -> false
            }
        }

        suspend fun launchRcloneFile(
            remote: String,
            path: String,
            resumePositionMs: Long? = null,
            resumeProgressFraction: Float? = null,
            startFromBeginning: Boolean = false,
        ): Boolean {
            // Trakt and Save use the title this file was matched to, if its lookup ever found one.
            com.nuvio.app.features.rclone.RcloneTracking.remember(remote, path)
            val playback = RcloneLibrary.playback(remote, path, externalPlayer = playerSettingsUiState.externalPlayerEnabled) ?: return false
            val folder = RclonePaths.parent(path)
            val playerLaunch = PlayerLaunch(
                profileId = activePlaybackProfileId,
                title = playback.title,
                sourceUrl = playback.url,
                sourceHeaders = playback.headers,
                externalSubtitles = playback.subtitles,
                streamTitle = playback.title,
                streamSubtitle = "$remote:$folder",
                providerName = "rclone",
                providerAddonId = "cloud:rclone",
                contentType = CloudLibraryContentType,
                videoId = playback.videoId,
                parentMetaId = playback.videoId,
                parentMetaType = CloudLibraryContentType,
                initialPositionMs = if (startFromBeginning) 0L else (resumePositionMs ?: 0L),
                initialProgressFraction = if (startFromBeginning) null else resumeProgressFraction,
            )
            if (playerSettingsUiState.externalPlayerEnabled) {
                openExternalPlayback(playerLaunch)
            } else {
                val launchId = PlayerLaunchStore.put(playerLaunch)
                navController.navigate(PlayerRoute(launchId = launchId, title = playerLaunch.title))
            }
            return true
        }

        // Play from the in-app browser's file sheet: the browser sits above the app, so it steps aside (alive, hidden) and the player opens.
        DisposableEffect(navController) {
            BrowserPlayRequests.handler = { launch ->
                if (playerSettingsUiState.externalPlayerEnabled) {
                    // Same as every other way in: the external player gets the file and the browser stays where it is.
                    coroutineScope.launch { openExternalPlayback(launch) }
                } else {
                    WebResolverHost.hideBrowserForPlayback()
                    val launchId = PlayerLaunchStore.put(launch)
                    navController.navigate(PlayerRoute(launchId = launchId, title = launch.title))
                }
            }
            onDispose { BrowserPlayRequests.handler = null }
        }

        val batchPickRequest by BatchDownloadCoordinator.pickRequest.collectAsStateWithLifecycle()
        LaunchedEffect(batchPickRequest) {
            val request = batchPickRequest ?: return@LaunchedEffect
            BatchDownloadCoordinator.consumePickRequest()
            val meta = request.meta
            val episode = request.episode
            val target = meta.batchTargetFor(episode, request.season)
            val launchId = StreamLaunchStore.put(
                StreamLaunch(
                    profileId = activePlaybackProfileId,
                    type = meta.type,
                    videoId = target.streamVideoId,
                    parentMetaId = meta.id,
                    parentMetaType = meta.type,
                    title = meta.name,
                    logo = meta.logo,
                    poster = meta.poster,
                    background = meta.background,
                    seasonNumber = target.season,
                    episodeNumber = target.episode,
                    episodeTitle = episode.title,
                    episodeThumbnail = episode.thumbnail,
                    pauseDescription = episode.overview,
                    manualSelection = true,
                    pick = StreamPick(
                        offerMatch = request.offerMatch,
                        matchByDefault = request.matchByDefault,
                        onPicked = { stream, match -> BatchDownloadCoordinator.onPicked(request, stream, match) },
                        onClosed = { BatchDownloadCoordinator.endPick() },
                    ),
                ),
            )
            navController.navigate(StreamRoute(launchId = launchId, title = meta.name))
        }

        fun launchPlaybackWithDownloadPreference(
            type: String,
            videoId: String,
            parentMetaId: String,
            parentMetaType: String,
            title: String,
            logo: String?,
            poster: String?,
            background: String?,
            seasonNumber: Int?,
            episodeNumber: Int?,
            episodeTitle: String?,
            episodeThumbnail: String?,
            pauseDescription: String?,
            resumePositionMs: Long?,
            resumeProgressFraction: Float?,
            manualSelection: Boolean,
            startFromBeginning: Boolean,
            forceExternalPlayer: Boolean = false,
        ) {
            val targetResumePositionMs = if (startFromBeginning) 0L else (resumePositionMs ?: 0L)
            val targetResumeProgressFraction = if (startFromBeginning) null else resumeProgressFraction

            fun openStreams() {
                // A browser / link download has no streams: its file is gone, so say so instead of searching.
                if (parentMetaId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX)) {
                    NuvioToastController.show(localCopyUnavailableMessage)
                    return
                }
                val isPartyMedia = PartyRepository.state.value.party?.media?.key ==
                    partyMediaKey(parentMetaType, parentMetaId, seasonNumber, episodeNumber)
                if (!isPartyMedia && !PlaybackAvailability.current().canPlay(type, videoId, parentMetaId, seasonNumber, episodeNumber)) {
                    NuvioToastController.show(playbackUnavailableMessage)
                    return
                }

                val streamLaunchId = StreamLaunchStore.put(
                    StreamLaunch(
                        profileId = activePlaybackProfileId,
                        type = type,
                        videoId = videoId,
                        parentMetaId = parentMetaId,
                        parentMetaType = parentMetaType,
                        title = title,
                        logo = logo,
                        poster = poster,
                        background = background,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        episodeTitle = episodeTitle,
                        episodeThumbnail = episodeThumbnail,
                        pauseDescription = pauseDescription,
                        resumePositionMs = if (startFromBeginning) 0L else resumePositionMs,
                        resumeProgressFraction = targetResumeProgressFraction,
                        manualSelection = manualSelection,
                        startFromBeginning = startFromBeginning,
                        forceExternalPlayer = forceExternalPlayer,
                    ),
                )
                navController.navigate(
                    StreamRoute(launchId = streamLaunchId, title = title),
                )
            }

            if (!manualSelection) {
                // The file checks hit the document provider: look off the main thread, then carry on here.
                coroutineScope.launch {
                    val local = DownloadsRepository.findPlayableLocalDownload(
                        parentMetaId = parentMetaId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        videoId = videoId,
                    )
                    val downloadedItem = local?.item
                    val localSourceUrl = local?.uri
                    if (downloadedItem != null && !localSourceUrl.isNullOrBlank()) {
                        val archive = ArchivePlayGate.inspect(downloadedItem, localSourceUrl)
                        if (archive != null) {
                            ArchivePrompts.show(
                                ArchivePrompt(
                                    info = archive,
                                    onPlayDirect = { url -> coroutineScope.launch { openDownloadedItemResolved(downloadedItem, url) } },
                                    onExtracted = { updated -> coroutineScope.launch { openDownloadedItemResolved(updated) } },
                                ),
                            )
                            return@launch
                        }
                        val playerLaunch = PlayerLaunch(
                            profileId = activePlaybackProfileId,
                            title = title,
                            sourceUrl = localSourceUrl,
                            sourceHeaders = emptyMap(),
                            sourceResponseHeaders = emptyMap(),
                            externalSubtitles = DownloadSubtitles.localSubtitles(localSourceUrl),
                            logo = logo,
                            poster = poster,
                            background = background,
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            episodeTitle = episodeTitle,
                            episodeThumbnail = episodeThumbnail,
                            streamTitle = downloadedItem.streamTitle.ifBlank { title },
                            streamSubtitle = downloadedItem.streamSubtitle,
                            pauseDescription = pauseDescription,
                            providerName = downloadedItem.providerName.ifBlank { downloadedProviderLabel },
                            providerAddonId = downloadedItem.providerAddonId,
                            contentType = type,
                            videoId = videoId,
                            parentMetaId = parentMetaId,
                            parentMetaType = parentMetaType,
                            initialPositionMs = targetResumePositionMs,
                            initialProgressFraction = targetResumeProgressFraction,
                        )
                        if (forceExternalPlayer || playerSettingsUiState.externalPlayerEnabled) {
                            openExternalPlayback(playerLaunch)
                            return@launch
                        }
                        val launchId = PlayerLaunchStore.put(playerLaunch)
                        navController.navigate(PlayerRoute(launchId = launchId, title = playerLaunch.title))
                        return@launch
                    }
                    if (DownloadsRepository.findFolderAccessLostDownload(parentMetaId, seasonNumber, episodeNumber, videoId) != null) {
                        NuvioToastController.show(localCopyUnavailableMessage)
                    }
                    if (local == null) {
                        val partialItem = withContext(Dispatchers.Default) {
                            DownloadsRepository.findPartialPlayableDownload(parentMetaId, seasonNumber, episodeNumber, videoId)
                        }
                        if (partialItem != null) openDownloadedItem(partialItem) else openStreams()
                    } else {
                        openStreams()
                    }
                }
                return
            }

            openStreams()
        }

        fun openPartyMedia(media: PartyMedia) {
            if (navController.currentRoute is PlayerRoute) navController.popBackStack()
            val resumePositionMs = PartyRepository.playback.value
                ?.takeIf { it.mediaKey == null || it.mediaKey == media.key }
                ?.let { PartySync.expectedPositionMs(it, PartyRepository.nowMs()) }
            launchPlaybackWithDownloadPreference(
                type = media.type,
                videoId = media.videoId ?: media.metaId,
                parentMetaId = media.metaId,
                parentMetaType = media.metaType,
                title = media.title,
                logo = media.logo,
                poster = media.poster,
                background = media.background,
                seasonNumber = media.season,
                episodeNumber = media.episode,
                episodeTitle = media.episodeTitle,
                episodeThumbnail = null,
                pauseDescription = null,
                resumePositionMs = resumePositionMs,
                resumeProgressFraction = null,
                manualSelection = true,
                startFromBeginning = resumePositionMs == null,
            )
        }

        val onPlay: ContentPlayAction =
            { type, videoId, parentMetaId, parentMetaType, title, logo, poster, background, seasonNumber, episodeNumber, episodeTitle, episodeThumbnail, pauseDescription, resumePositionMs ->
                launchPlaybackWithDownloadPreference(
                    type = type,
                    videoId = videoId,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle,
                    episodeThumbnail = episodeThumbnail,
                    pauseDescription = pauseDescription,
                    resumePositionMs = resumePositionMs,
                    resumeProgressFraction = null,
                    manualSelection = false,
                    startFromBeginning = false,
                )
            }

        val onPlayManually: ContentPlayAction =
            { type, videoId, parentMetaId, parentMetaType, title, logo, poster, background, seasonNumber, episodeNumber, episodeTitle, episodeThumbnail, pauseDescription, resumePositionMs ->
                launchPlaybackWithDownloadPreference(
                    type = type,
                    videoId = videoId,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle,
                    episodeThumbnail = episodeThumbnail,
                    pauseDescription = pauseDescription,
                    resumePositionMs = resumePositionMs,
                    resumeProgressFraction = null,
                    manualSelection = true,
                    startFromBeginning = false,
                )
            }


        val onPlayExternally: ContentPlayAction =
            { type, videoId, parentMetaId, parentMetaType, title, logo, poster, background, seasonNumber, episodeNumber, episodeTitle, episodeThumbnail, pauseDescription, resumePositionMs ->
                launchPlaybackWithDownloadPreference(
                    type = type,
                    videoId = videoId,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle,
                    episodeThumbnail = episodeThumbnail,
                    pauseDescription = pauseDescription,
                    resumePositionMs = resumePositionMs,
                    resumeProgressFraction = null,
                    manualSelection = false,
                    startFromBeginning = false,
                    forceExternalPlayer = true,
                )
            }

        val onPlayFromStart: ContentPlayAction =
            { type, videoId, parentMetaId, parentMetaType, title, logo, poster, background, seasonNumber, episodeNumber, episodeTitle, episodeThumbnail, pauseDescription, _ ->
                launchPlaybackWithDownloadPreference(
                    type = type,
                    videoId = videoId,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle,
                    episodeThumbnail = episodeThumbnail,
                    pauseDescription = pauseDescription,
                    resumePositionMs = 0L,
                    resumeProgressFraction = null,
                    manualSelection = false,
                    startFromBeginning = true,
                )
            }
        LaunchedEffect(Unit) {
            PartyRepository.events.collect { event ->
                val message = when (event) {
                    is PartyEvent.MemberJoined -> getString(Res.string.party_member_joined, event.name)
                    is PartyEvent.MemberLeft -> getString(Res.string.party_member_left, event.name)
                    PartyEvent.Removed -> getString(Res.string.party_removed)
                    PartyEvent.Ended -> getString(Res.string.party_ended)
                    PartyEvent.EndFailed -> getString(Res.string.party_end_failed)
                    is PartyEvent.MediaChanged -> getString(Res.string.party_media_changed, event.media.title)
                    is PartyEvent.ControlChanged -> getString(
                        if (event.hostOnly) Res.string.party_control_host_only else Res.string.party_control_everyone,
                    )
                }
                NuvioToastController.show(message)
            }
        }

        val onCatalogClick: (HomeCatalogSection) -> Unit = { section ->
            val launchId = CatalogLaunchStore.put(
                CatalogLaunch(
                    title = section.title,
                    subtitle = section.subtitle,
                    target = section.target,
                ),
            )
            navController.navigate(
                CatalogRoute(
                    launchId = launchId,
                    title = section.title,
                    subtitle = section.subtitle,
                ),
            )
        }

        val librarySectionSubtitle = when (librarySourceMode) {
            LibrarySourceMode.LOCAL -> stringResource(Res.string.compose_catalog_subtitle_library)
            LibrarySourceMode.TRAKT -> stringResource(Res.string.compose_catalog_subtitle_trakt_library)
            LibrarySourceMode.SIMKL -> stringResource(Res.string.compose_catalog_subtitle_simkl_library)
                                    LibrarySourceMode.MDBLIST -> stringResource(Res.string.library_mdblist_title)
            LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_title)
            LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_title)
            LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_title)
        }

        val openLibraryDetails: (LibraryItem) -> Unit = { item ->
            navController.navigate(
                DetailRoute(type = item.type, id = item.id, title = item.name),
            )
        }
        val openLibraryItem: (LibraryItem) -> Unit = openLibraryItem@{ item ->
            if (ForkLibraryHooks.openCloudFolder(item.id) { activateTab(AppScreenTab.Search) }) return@openLibraryItem // fork:library:cloud-folder
            val download = item.takeIf { it.type.equals("movie", ignoreCase = true) }
                ?.let { DownloadsRepository.findPlayableDownload(parentMetaId = it.id) }
            if (download != null) libraryPlayChoice = item to download else openLibraryDetails(item)
        }

        val resolveLibrarySectionTitle = rememberLibrarySectionTitleResolver()

        val onLibrarySectionViewAllClick: (LibrarySection, LibrarySortOption) -> Unit = { section, sortOption ->
            val sectionTitle = resolveLibrarySectionTitle(section.type, section.displayTitle)
            val launchId = CatalogLaunchStore.put(
                CatalogLaunch(
                    title = sectionTitle,
                    subtitle = librarySectionSubtitle,
                    target = CatalogTarget.Library(
                        contentType = section.items.firstOrNull()?.type ?: "movie",
                        sectionType = section.type,
                        sortOption = sortOption,
                    ),
                ),
            )
            navController.navigate(
                CatalogRoute(
                    launchId = launchId,
                    title = sectionTitle,
                    subtitle = librarySectionSubtitle,
                ),
            )
        }

        fun canPlayContinueWatching(item: ContinueWatchingItem): Boolean =
            item.isCloudLibraryContinueWatchingItem() || playbackAvailability.canPlay(
                type = item.parentMetaType,
                videoId = item.videoId,
                parentMetaId = item.parentMetaId,
                seasonNumber = item.seasonNumber,
                episodeNumber = item.episodeNumber,
            )

        fun canSelectContinueWatchingStreams(item: ContinueWatchingItem): Boolean =
            !item.isCloudLibraryContinueWatchingItem() &&
                playbackAvailability.canOfferManualPlay(item.parentMetaType, item.videoId)

        val openContinueWatching: (ContinueWatchingItem, Boolean, Boolean) -> Unit = { item, manualSelection, startFromBeginning ->
            resumePromptItem = null
            val rcloneTarget = RclonePaths.parseVideoId(item.videoId)
            if (item.isCloudLibraryContinueWatchingItem() && rcloneTarget != null) {
                coroutineScope.launch {
                    val launched = launchRcloneFile(
                        remote = rcloneTarget.first,
                        path = rcloneTarget.second,
                        resumePositionMs = item.resumePositionMs,
                        resumeProgressFraction = item.resumeProgressFraction,
                        startFromBeginning = startFromBeginning,
                    )
                    if (!launched) NuvioToastController.show(cloudLibraryPlayFailedText)
                }
            } else if (item.isCloudLibraryContinueWatchingItem()) {
                coroutineScope.launch {
                    when (
                        val lookup = CloudLibraryRepository.findPlaybackTargetForProgressResult(
                            contentId = item.parentMetaId,
                            videoId = item.videoId,
                        )
                    ) {
                        is CloudLibraryPlaybackTargetLookupResult.Found -> {
                            val launched = launchCloudLibraryFile(
                                item = lookup.target.item,
                                file = lookup.target.file,
                                resumePositionMs = item.resumePositionMs,
                                resumeProgressFraction = item.resumeProgressFraction,
                                startFromBeginning = startFromBeginning,
                            )
                            if (!launched) {
                                NuvioToastController.show(cloudLibraryPlayFailedText)
                            }
                        }

                        CloudLibraryPlaybackTargetLookupResult.Disabled -> {
                            NuvioToastController.show(cloudLibraryPlayDisabledText)
                        }

                        is CloudLibraryPlaybackTargetLookupResult.NotConnected -> {
                            val providerName = lookup.providerName?.takeIf { it.isNotBlank() }
                            NuvioToastController.show(
                                providerName?.let { name ->
                                    getString(Res.string.cloud_library_play_provider_not_connected, name)
                                }
                                    ?: cloudLibraryPlayNotConnectedText,
                            )
                        }

                        CloudLibraryPlaybackTargetLookupResult.NotFound -> {
                            NuvioToastController.show(cloudLibraryPlayFailedText)
                        }
                    }
                }
            } else {
                launchPlaybackWithDownloadPreference(
                    type = item.parentMetaType,
                    videoId = item.videoId,
                    parentMetaId = item.parentMetaId,
                    parentMetaType = item.parentMetaType,
                    title = item.title,
                    logo = item.logo,
                    poster = item.poster,
                    background = item.playbackBackground(),
                    seasonNumber = item.seasonNumber,
                    episodeNumber = item.episodeNumber,
                    episodeTitle = item.episodeTitle,
                    episodeThumbnail = item.episodeThumbnail,
                    pauseDescription = item.pauseDescription,
                    resumePositionMs = item.resumePositionMs,
                    resumeProgressFraction = item.resumeProgressFraction,
                    manualSelection = manualSelection,
                    startFromBeginning = startFromBeginning,
                )
            }
        }

        val onContinueWatchingClick: (ContinueWatchingItem) -> Unit = { item ->
            if (
                !item.hasNoDetailsPage() &&
                continueWatchingPreferencesUiState.clickAction.opensDetails(item)
            ) {
                navController.navigate(item.toContinueWatchingDetailRoute())
            } else {
                openContinueWatching(item, false, false)
            }
        }

        val onContinueWatchingStartFromBeginning: (ContinueWatchingItem) -> Unit = { item ->
            openContinueWatching(item, false, true)
        }

        val onContinueWatchingPlayManually: (ContinueWatchingItem) -> Unit = { item ->
            openContinueWatching(item, true, false)
        }

        val onContinueWatchingRemove: (ContinueWatchingItem) -> Unit = { item ->
            continueWatchingDisintegrationRequests.arm(continueWatchingItemKey(item))
            // A card of a run the account is in is dropped by closing the session: that takes it out
            // of the row on every device and keeps the watch history, which a local key cannot do.
            // Only the run's own card ends the run on the account. The row places cards with the
            // optimistic runs too, so the card is matched against the same list.
            val accountRuns = SimklSyncRepository.state.value.snapshot.rewatchRuns
            val run = if (
                item.isNextUp &&
                isRewatchRunCard(
                    runs = ContinueWatchingRewatchMarks.rowRuns(accountRuns),
                    contentId = item.parentMetaId,
                    seedSeason = item.nextUpSeedSeasonNumber,
                    seedEpisode = item.nextUpSeedEpisodeNumber,
                )
            ) {
                accountRuns.firstOrNull { run -> run.matches(item.parentMetaId) }
            } else {
                null
            }
            if (run != null) {
                val closeProfileId = ProfileRepository.activeProfileId
                coroutineScope.launch {
                    val snapshot = SimklSyncRepository.state.value.snapshot
                    val media = snapshot.mediaReference(
                        contentId = run.contentId,
                        contentType = "series",
                    )
                    if (!SimklMutationRepository.closeRunningRewatchSession(media)) return@launch
                    // A close is not a dismissal: a later run of the same title must be able to show up
                    // again. So every dismissal saved under any id form of the run goes, the card's
                    // own one included, and only for the profile that asked for the close.
                    if (ProfileRepository.activeProfileId != closeProfileId) return@launch
                    (run.matchKeys + item.parentMetaId)
                        .map(String::trim)
                        .filter(String::isNotEmpty)
                        .distinct()
                        .forEach(ContinueWatchingPreferencesRepository::removeDismissedNextUpKeysForContent)
                }
            } else if (item.isNextUp) {
                ContinueWatchingPreferencesRepository.addDismissedNextUpKey(
                    nextUpDismissKey(
                        item.parentMetaId,
                        item.nextUpSeedSeasonNumber,
                        item.nextUpSeedEpisodeNumber,
                    ),
                )
            } else {
                WatchProgressRepository.removeProgress(contentId = item.parentMetaId)
            }
        }

        val onContinueWatchingMarkWatched: (ContinueWatchingItem) -> Unit = { item ->
            continueWatchingDisintegrationRequests.arm(continueWatchingItemKey(item))
            ContinueWatchingRewatchMarks.recordMark(item)
            WatchingActions.markContinueWatchingWatched(item)
        }

        val onContinueWatchingLongPress: (ContinueWatchingItem) -> Unit = { item ->
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            val zoomAnchor = PosterZoomAnchorHolder.consume()
            selectedContinueWatchingZoomAnchor = zoomAnchor
            selectedContinueWatchingForActions = item
        }

        val onLiveTvChannelClick: (LiveTvChannel) -> Unit = { channel ->
            coroutineScope.launch {
                val playableChannel = runCatching {
                    LiveTvRepository.prepareForPlayback(channel)
                }.getOrDefault(channel)
                val launchId = PlayerLaunchStore.put(
                    PlayerLaunch(
                        profileId = activePlaybackProfileId,
                        title = playableChannel.name,
                        sourceUrl = playableChannel.streamUrl,
                        sourceHeaders = playableChannel.headers,
                        streamType = playableChannel.streamType,
                        logo = playableChannel.logoUrl,
                        streamTitle = playableChannel.name,
                        streamSubtitle = playableChannel.group,
                        providerName = "Live TV",
                        providerAddonId = "live-tv",
                        contentType = "live",
                        videoId = playableChannel.id,
                        parentMetaId = playableChannel.id,
                        parentMetaType = "live",
                    ),
                )
                navController.navigate(PlayerRoute(launchId = launchId))
            }
        }

        val onLiveTvVodClick: (LiveTvVodPlayback) -> Unit = { vod ->
            val launchId = PlayerLaunchStore.put(
                PlayerLaunch(
                    profileId = activePlaybackProfileId,
                    title = vod.title,
                    sourceUrl = vod.streamUrl,
                    sourceHeaders = vod.headers,
                    streamType = vod.streamType,
                    poster = vod.posterUrl,
                    background = vod.episodeThumbnail ?: vod.posterUrl,
                    seasonNumber = vod.seasonNumber,
                    episodeNumber = vod.episodeNumber,
                    episodeTitle = vod.episodeTitle,
                    episodeThumbnail = vod.episodeThumbnail,
                    streamTitle = vod.episodeTitle ?: vod.title,
                    providerName = "Live TV",
                    providerAddonId = "live-tv",
                    contentType = "vod",
                    videoId = null,
                    parentMetaId = vod.id,
                    parentMetaType = "live",
                ),
            )
            navController.navigate(PlayerRoute(launchId = launchId))
        }

        AppUpdaterHost(
            controller = appUpdaterController,
            modifier = Modifier.fillMaxSize(),
        ) {
            val settingsRouteBarVisible = currentRoute is SettingsDestinationRoute
            val settingsRouteBarBackdrop = rememberNuvioBackdrop()
            var settingsRouteBarOverlay by remember { mutableStateOf(0.dp) }
            val settingsRouteBottomOverlay = when {
                currentRoute !is SettingsDestinationRoute -> 0.dp
                else -> settingsRouteBarOverlay
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.nuvio.colors.background),
            ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (selectedPosterActionTarget != null || selectedContinueWatchingZoomAnchor != null) {
                            Modifier.nuvioBackdropSource(posterOverlayBackdrop)
                        } else {
                            Modifier
                        },
                    )
                    .background(MaterialTheme.nuvio.colors.background),
            ) {
            val verticalBarPadding = LocalVerticalBarPadding.current
            val drawsUnderVerticalBar = currentRoute.drawsUnderVerticalBar(selectedTab)
            SharedTransitionLayout {
                CompositionLocalProvider(
                    LocalNuvioBottomNavigationOverlayPadding provides settingsRouteBottomOverlay,
                    LocalPosterClickAnchor provides if (posterNavigationEnabled) posterNavigation::prepare else null,
                    LocalVerticalBarPadding provides if (drawsUnderVerticalBar) verticalBarPadding else PaddingValues(),
                    LocalLibraryMembershipLookup provides libraryMembershipLookup,
                ) {
                NavDisplay(
                    backStack = navBackStack,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (settingsRouteBarVisible) Modifier.nuvioBackdropSource(settingsRouteBarBackdrop) else Modifier)
                        .padding(if (drawsUnderVerticalBar) PaddingValues() else verticalBarPadding),
                    onBack = { navController.popBackStack() },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                        routeDisposalDecorator,
                    ),
                    sharedTransitionScope = this@SharedTransitionLayout,
                    entryProvider = entryProvider<NavKey> {
                entry<TabsRoute> {
                    MainTabsDestination(
                        selectedTab = selectedTab,
                        initialHomeReady = initialHomeReady,
                        rootRouteActive = currentRoute is TabsRoute,
                        showLiveTvInNavigation = showLiveTvInNavigation,
                        requests = remember(
                            homeScrollToTopRequests,
                            searchScrollToTopRequests,
                            libraryScrollToTopRequests,
                            liveTvScrollToTopRequests,
                            settingsRootActionRequests,
                        ) {
                            AppTabRequests(
                                homeScrollToTopRequests = homeScrollToTopRequests,
                                searchScrollToTopRequests = searchScrollToTopRequests,
                                libraryScrollToTopRequests = libraryScrollToTopRequests,
                                liveTvScrollToTopRequests = liveTvScrollToTopRequests,
                                settingsRootActionRequests = settingsRootActionRequests,
                            )
                        },
                        state = remember(
                            searchListState,
                            activeProfileIndex,
                            searchFocusRequestCount,
                            currentRoute is TabsRoute,
                            libraryDisintegrationRequests.current,
                            continueWatchingDisintegrationRequests.current,
                            requestedSettingsPageName,
                        ) {
                            AppTabState(
                                searchListState = searchListState,
                                profileId = activeProfileIndex,
                                searchFocusRequestCount = searchFocusRequestCount,
                                rootActionsEnabled = currentRoute is TabsRoute,
                                animateHomeCollectionGifs = currentRoute is TabsRoute,
                                libraryDisintegrationRequest = libraryDisintegrationRequests.current,
                                continueWatchingDisintegrationRequest = continueWatchingDisintegrationRequests.current,
                                requestedSettingsPageName = requestedSettingsPageName,
                            )
                        },
                        actions = { isTabletLayout ->
                            AppTabActions(
                                onCatalogClick = onCatalogClick,
                                onPosterClick = navController::openPreview,
                                onPosterLongClick = { meta ->
                                    openPosterActions(PosterActionTarget(preview = meta))
                                },
                                onLibraryPosterClick = openLibraryItem,
                                onLibraryPosterLongClick = { item, section ->
                                    openPosterActions(
                                        PosterActionTarget(
                                            preview = item.toMetaPreview(),
                                            libraryItem = item,
                                            libraryListKey = section.type,
                                        ),
                                    )
                                },
                                onLibrarySectionViewAllClick = onLibrarySectionViewAllClick,
                                onCloudFilePlay = { item, file ->
                                    coroutineScope.launch {
                                        val resumeItem = WatchProgressRepository
                                            .progressForVideo(
                                                videoId = item.playbackVideoId(file),
                                                parentMetaId = item.id,
                                            )
                                            ?.takeIf { it.isResumable }
                                            ?.toContinueWatchingItem()
                                        if (
                                            !launchCloudLibraryFile(
                                                item = item,
                                                file = file,
                                                resumePositionMs = resumeItem?.resumePositionMs,
                                                resumeProgressFraction = resumeItem?.resumeProgressFraction,
                                            )
                                        ) {
                                            NuvioToastController.show(cloudLibraryPlayFailedText)
                                        }
                                    }
                                },
                                onConnectCloudClick = {
                                    requestedSettingsPageName = "Debrid"
                                    activateTab(AppScreenTab.Settings)
                                },
                                onConnectRcloneClick = {
                                    RcloneSettingsFocus.request()
                                    requestedSettingsPageName = SettingsPage.Debrid.name
                                    activateTab(AppScreenTab.Settings)
                                },
                                onDownloadsClick = { navController.navigate(DownloadsRoute(downloadsTitle)) },
                                onBrowserClick = { WebResolverHost.openBrowser() },
                                onOpenDownload = ::openDownloadedItem,
                                onCalendarClick = { navController.navigate(CalendarRoute(calendarTitle)) },
                                onContinueWatchingClick = onContinueWatchingClick,
                                onContinueWatchingLongPress = onContinueWatchingLongPress,
                                onLiveTvChannelClick = onLiveTvChannelClick,
                                onLiveTvVodClick = onLiveTvVodClick,
                                onSwitchProfile = onSwitchProfile,
                                onEditProfile = pushEditProfile,
                                onHomescreenSettingsClick = { navController.navigate(HomescreenSettingsRoute(homescreenSettingsTitle)) },
                                onCatalogsSettingsClick = { navController.navigate(CatalogsSettingsRoute(catalogsSettingsTitle)) },
                                onMetaScreenSettingsClick = { navController.navigate(MetaScreenSettingsRoute(metaScreenSettingsTitle)) },
                                onContinueWatchingSettingsClick = { navController.navigate(ContinueWatchingSettingsRoute(continueWatchingSettingsTitle)) },
                                onAddonsSettingsClick = { navController.navigate(AddonsSettingsRoute(addonsSettingsTitle)) },
                                onPluginsSettingsClick = {
                                    if (AppFeaturePolicy.pluginsEnabled) {
                                        navController.navigate(PluginsSettingsRoute(pluginsSettingsTitle))
                                    }
                                },
                                onAccountSettingsClick = { navController.navigate(AccountSettingsRoute(accountSettingsTitle)) },
                                onSupportersContributorsSettingsClick = {
                                    if (AppFeaturePolicy.supportersContributorsPageEnabled) {
                                        navController.navigate(SupportersContributorsSettingsRoute(supportersSettingsTitle))
                                    }
                                },
                                onLicensesAttributionsSettingsClick = {
                                    navController.navigate(LicensesAttributionsSettingsRoute(licensesSettingsTitle))
                                },
                                onWhatsNewSettingsClick = {
                                    navController.navigate(WhatsNewSettingsRoute(whatsNewSettingsTitle))
                                },
                                onCheckForUpdatesClick = if (AppFeaturePolicy.inAppUpdaterEnabled) {
                                    {
                                        appUpdaterController.checkForUpdates(
                                            force = true,
                                            showNoUpdateFeedback = true,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onTestUpdateBannerClick = if (
                                    AppFeaturePolicy.inAppUpdaterEnabled && AppUpdaterPlatform.isDebugBuild
                                ) {
                                    appUpdaterController::showDebugTestUpdate
                                } else {
                                    null
                                },
                                onCollectionsSettingsClick = { navController.navigate(CollectionsRoute(collectionsTitle)) },
                                onWatchPartySettingsClick = { navController.navigate(PartyRoute(title = watchPartyTitle)) },
                                onFolderClick = { collectionId, folderId ->
                                    val folderTitle = CollectionRepository.collections.value
                                        .firstOrNull { it.id == collectionId }
                                        ?.folders
                                        ?.firstOrNull { it.id == folderId }
                                        ?.title
                                        .orEmpty()
                                    navController.navigate(
                                        FolderDetailRoute(
                                            collectionId = collectionId,
                                            folderId = folderId,
                                            title = folderTitle.ifBlank { collectionsTitle },
                                        )
                                    )
                                },
                                onRequestedSettingsPageConsumed = {
                                    requestedSettingsPageName = null
                                },
                                onInitialHomeContentRendered = { initialHomeReady = true },
                            )
                        },
                        onBack = {
                            if (selectedTab != AppScreenTab.Home) {
                                activateTab(AppScreenTab.Home)
                            } else {
                                showExitConfirmation = !showExitConfirmation
                            }
                        },
                        onTabSelected = ::handleRootTabClick,
                        onProfileSelected = onNavigationProfileSelected,
                        onAddProfileRequested = onSwitchProfile,
                    )
                }
                entry<DetailRoute> { route ->
                    OpaqueAppSurfaces {
                        DetailsDestination(
                            route = route,
                            navController = navController,
                            onPlay = onPlay,
                            onPlayManually = onPlayManually,
                            onPlayExternally = onPlayExternally,
                            onPlayFromStart = onPlayFromStart,
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedVisibilityScope = LocalNavAnimatedContentScope.current,
                        )
                    }
                }
                entry<PersonDetailRoute> { route ->
                    OpaqueAppSurfaces {
                        PersonDestination(
                            route = route,
                            navController = navController,
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedVisibilityScope = LocalNavAnimatedContentScope.current,
                        )
                    }
                }
                entry<EntityBrowseRoute> { route ->
                    EntityDestination(route = route, navController = navController)
                }
                entry<StreamRoute> { route ->
                    OpaqueAppSurfaces {
                        StreamDestination(
                            route = route,
                            onLandscapeLoadingChanged = { visible ->
                                if (currentRoute == route) streamLandscapeLoadingVisible = visible
                            },
                            navController = navController,
                            p2pEnabled = p2pSettingsUiState.p2pEnabled,
                            openExternalPlayback = ::openExternalPlayback,
                            openExternalStreamUrl = ::openExternalStreamUrl,
                            openDownload = ::openDownloadedItem, // fork:hotfix451
                        )
                    }
                }
                entry<PlayerRoute>(
                    metadata = NavDisplay.transitionSpec {
                        fadeIn(animationSpec = tween(220)) togetherWith
                            fadeOut(animationSpec = tween(220))
                    } + NavDisplay.popTransitionSpec {
                        fadeIn(animationSpec = tween(220)) togetherWith
                            fadeOut(animationSpec = tween(220))
                    },
                ) { route ->
                    DisposableEffect(route) {
                        visiblePlayerEntries += 1
                        onDispose { visiblePlayerEntries -= 1 }
                    }
                    if (
                        MiniPlayerController.isHostedRoute(
                            route = route,
                            topPlayerRoute = navController.currentRoute as? PlayerRoute,
                            enabled = miniPlayerHostEnabled,
                        )
                    ) {
                        HostedPlayerRoutePlaceholder(route)
                    } else {
                    DisposableEffect(Unit) {
                        AppBackgroundRepository.suspend()
                        onDispose { AppBackgroundRepository.resume() }
                    }
                    OpaqueAppSurfaces {
                        PlayerDestination(
                            route = route,
                            navController = navController,
                            externalPlayerId = playerSettingsUiState.externalPlayerId,
                            externalPlayerNotConfiguredText = externalPlayerNotConfiguredText,
                            externalPlayerFailedText = externalPlayerFailedText,
                            onExternalPlayerLaunch = { launch, contentEndSeconds ->
                                lastExternalPlayerLaunch = launch
                                lastExternalContentEndSeconds = contentEndSeconds
                            },
                            launchExternalPlayer = launchExternalPlayer,
                            openExternalStreamUrl = ::openExternalStreamUrl,
                            onOpenPartyMedia = ::openPartyMedia,
                        )
                    }
                    }
                }
                entry<CatalogRoute> { route ->
                    CatalogDestination(
                        route = route,
                        navController = navController,
                        onPosterLongClick = openPosterActions,
                    )
                }
                entry<HomescreenSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        HomescreenSettingsScreen(onBack = onBack)
                    }
                }
                entry<CatalogsSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        CatalogsSettingsScreen(onBack = onBack)
                    }
                }
                entry<MetaScreenSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        MetaScreenSettingsScreen(onBack = onBack)
                    }
                }
                entry<ContinueWatchingSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        ContinueWatchingSettingsScreen(onBack = onBack)
                    }
                }
                entry<ProfileEditRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        ProfileEditScreen(
                            profile = ProfileRepository.state.value.activeProfile,
                            onBack = onBack,
                            onSaved = onBack,
                        )
                    }
                }
                entry<DownloadsRoute> { route ->
                    DownloadsDestination(
                        route = route,
                        navController = navController,
                        onOpenDownload = ::openDownloadedItem,
                    )
                }
                entry<DownloadsSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        DownloadsSettingsScreen(onBack = onBack)
                    }
                }
                entry<CalendarRoute> { route ->
                    CalendarDestination(route = route, navController = navController)
                }
                entry<AddonsSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        AddonsSettingsScreen(onBack = onBack)
                    }
                }
                if (AppFeaturePolicy.pluginsEnabled) {
                    entry<PluginsSettingsRoute> { route ->
                        SettingsDestination(route, navController) { onBack ->
                            PluginsSettingsScreen(onBack = onBack)
                        }
                    }
                    entry<PluginProviderTestRoute> { route ->
                        SettingsDestination(route, navController) { onBack ->
                            PluginProviderTestScreen(onBack = onBack, initialScraperId = route.scraperId)
                        }
                    }
                }
                entry<PartyRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        PartyScreen(
                            initialCode = route.code,
                            onBack = onBack,
                            onWatch = ::openPartyMedia,
                        )
                    }
                }
                entry<AccountSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        AccountSettingsScreen(onBack = onBack)
                    }
                }
                entry<SupportersContributorsSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        if (AppFeaturePolicy.supportersContributorsPageEnabled) {
                            SupportersContributorsSettingsScreen(onBack = onBack)
                        } else {
                            LaunchedEffect(Unit) { onBack() }
                        }
                    }
                }
                entry<LicensesAttributionsSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        LicensesAttributionsSettingsScreen(onBack = onBack)
                    }
                }
                entry<WhatsNewSettingsRoute> { route ->
                    SettingsDestination(route, navController) { onBack ->
                        WhatsNewSettingsScreen(onBack = onBack)
                    }
                }
                entry<CollectionsRoute> { route ->
                    CollectionsDestination(
                        route = route,
                        navController = navController,
                        newCollectionTitle = newCollectionTitle,
                    )
                }
                entry<CollectionEditorRoute> { route ->
                    CollectionEditorDestination(
                        route = route,
                        navController = navController,
                    )
                }
                entry<FolderDetailRoute> { route ->
                    FolderDestination(
                        route = route,
                        navController = navController,
                        onCatalogClick = onCatalogClick,
                        onPosterLongClick = openPosterActions,
                    )
                }
                    }.let { provider ->
                        { key ->
                            routeDisposalDecorator.register(
                                key = key,
                                entry = if (posterNavigationEnabled) {
                                    posterNavigationEntry(key, provider(key), posterNavigation)
                                } else {
                                    provider(key)
                                },
                            )
                        }
                    },
                )
                }
            }
            if (settingsRouteBarVisible) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    SettingsRouteNavigationBar(
                        isTabletLayout = maxWidth >= 768.dp,
                        showLiveTv = showLiveTvInNavigation,
                        backdrop = settingsRouteBarBackdrop,
                        onTabSelected = ::selectTabFromSettingsRoute,
                        onProfileSelected = onNavigationProfileSelected,
                        onAddProfileRequested = onSwitchProfile,
                        onBottomOverlayChanged = { settingsRouteBarOverlay = it },
                    )
                }
            }
            }

            MiniPlayerHost(
                hostedRoute = hostedPlayerRoute,
                topPlayerRoute = topPlayerRoute,
                onExpand = { route -> navController.navigate(route) },
            ) { route ->
                PlayerDestination(
                    route = route,
                    navController = navController,
                    externalPlayerId = playerSettingsUiState.externalPlayerId,
                    externalPlayerNotConfiguredText = externalPlayerNotConfiguredText,
                    externalPlayerFailedText = externalPlayerFailedText,
                    onExternalPlayerLaunch = { launch, contentEndSeconds ->
                        lastExternalPlayerLaunch = launch
                        lastExternalContentEndSeconds = contentEndSeconds
                    },
                    launchExternalPlayer = launchExternalPlayer,
                    openExternalStreamUrl = ::openExternalStreamUrl,
                    onOpenPartyMedia = ::openPartyMedia,
                    onBackOverride = {
                        if (navController.currentRoute == route) {
                            navController.popBackStack(expectedRoute = route)
                        } else {
                            MiniPlayerController.close()
                        }
                    },
                )
            }

            libraryPlayChoice?.let { (libraryItem, download) ->
                LibraryPlaySheet(
                    onDismiss = { libraryPlayChoice = null },
                    onPlay = { openDownloadedItem(download) },
                    onOpenDetails = { openLibraryDetails(libraryItem) },
                )
            }

            selectedPosterActionTarget?.let { posterActionTarget ->
                key(posterActionTarget) {
                    val preview = posterActionTarget.preview
                    val isSaved = LibraryRepository.isSaved(preview.id, preview.type)
                    val isWatched = WatchingState.isPosterWatched(
                        watchedKeys = watchedUiState.watchedKeys,
                        item = preview,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    )
                    val removesFromLibrary = isSaved
                    val libraryItem = posterActionTarget.libraryItem
                        ?: preview.toLibraryItem(savedAtEpochMs = 0L)
                    NuvioPosterZoomActionOverlay(
                        imageUrl = selectedPosterAnchor?.imageUrl ?: preview.poster,
                        title = preview.name,
                        subtitle = preview.releaseInfo
                            ?.takeIf { it.isNotBlank() }
                            ?.let { formatReleaseDateForDisplay(it) }
                            ?: preview.type.replaceFirstChar { char ->
                                if (char.isLowerCase()) char.titlecase() else char.toString()
                            },
                        isWatched = isWatched,
                        isInLibrary = posterActionTarget.libraryItem == null &&
                            libraryMembershipLookup.contains(preview.id, preview.type),
                        anchor = selectedPosterAnchor,
                        actions = listOf(
                            PosterZoomOverlayAction(
                                icon = if (isSaved) Icons.Default.DeleteOutline else Icons.Default.Add,
                                label = if (isSaved) {
                                    stringResource(Res.string.hero_remove_from_library)
                                } else {
                                    stringResource(Res.string.hero_add_to_library)
                                },
                                isDestructive = removesFromLibrary,
                                exitAnimation = if (removesFromLibrary && !isRemoteLibrarySource) {
                                    PosterZoomOverlayExitAnimation.DISINTEGRATE
                                } else {
                                    PosterZoomOverlayExitAnimation.COLLAPSE
                                },
                                onSelected = {
                                    if (posterActionTarget.libraryItem != null) {
                                        val animationKey = posterActionTarget.libraryListKey
                                            ?.let { listKey -> librarySectionItemKey(listKey, libraryItem) }
                                        if (isRemoteLibrarySource) {
                                            coroutineScope.launch {
                                                val listKey = posterActionTarget.libraryListKey
                                                val removeMembership: suspend (Set<TrackingProviderId>) ->
                                                    TrackingMembershipApplyResult = { confirmedProviders ->
                                                    if (listKey.isNullOrBlank()) {
                                                        val currentMembership = LibraryRepository.getMembershipSnapshot(libraryItem)
                                                        LibraryRepository.applyMembershipChanges(
                                                            item = libraryItem,
                                                            desiredMembership = currentMembership.mapValues { false },
                                                            confirmedRemovalProviders = confirmedProviders,
                                                        )
                                                    } else {
                                                        LibraryRepository.removeFromList(
                                                            item = libraryItem,
                                                            listKey = listKey,
                                                            confirmedRemovalProviders = confirmedProviders,
                                                        )
                                                    }
                                                }
                                                val removeMembershipWithAnimation:
                                                    suspend (Set<TrackingProviderId>) -> TrackingMembershipApplyResult =
                                                    { confirmedProviders ->
                                                        val request = if (removesFromLibrary) {
                                                            animationKey?.let(libraryDisintegrationRequests::arm)
                                                        } else {
                                                            null
                                                        }
                                                        try {
                                                            removeMembership(confirmedProviders).also { result ->
                                                                if (result.requiresRemovalConfirmation && request != null) {
                                                                    libraryDisintegrationRequests.cancel(request)
                                                                }
                                                            }
                                                        } catch (error: Throwable) {
                                                            request?.let(libraryDisintegrationRequests::cancel)
                                                            throw error
                                                        }
                                                    }
                                                executeTrackingMembershipOperation(
                                                    operation = { removeMembershipWithAnimation(emptySet()) },
                                                    onSuccess = { result ->
                                                        if (result.requiresRemovalConfirmation) {
                                                            pendingTrackingRemoval = PendingTrackingMembershipRemoval(
                                                                itemTitle = libraryItem.name,
                                                                confirmations = result.requiredRemovalConfirmations,
                                                                retry = removeMembershipWithAnimation,
                                                                onApplied = {},
                                                                onFailure = { error ->
                                                                    NuvioToastController.show(
                                                                        error.message
                                                                            ?: trackingListsUpdateFailedMessage,
                                                                    )
                                                                },
                                                            )
                                                        }
                                                    },
                                                    onFailure = { error ->
                                                        NuvioToastController.show(
                                                            error.message ?: trackingListsUpdateFailedMessage,
                                                        )
                                                    },
                                                )
                                            }
                                        } else {
                                            if (removesFromLibrary) {
                                                animationKey?.let(libraryDisintegrationRequests::arm)
                                            }
                                            LibraryRepository.remove(libraryItem.id)
                                        }
                                    } else {
                                        coroutineScope.launch {
                                            toggleLibraryWithFeedback(
                                                item = libraryItem,
                                                failureMessage = trackingListsUpdateFailedMessage,
                                                onRemovalConfirmation = { pending -> pendingTrackingRemoval = pending },
                                            )
                                        }
                                    }
                                },
                            ),
                            PosterZoomOverlayAction(
                                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                                label = stringResource(Res.string.library_manage_lists),
                                onSelected = {
                                    pickerItem = libraryItem
                                    pickerTitle = preview.name
                                    pickerTabs = LibraryRepository.libraryListTabs(libraryItem)
                                    pickerMembership = pickerTabs.associate { it.key to false }
                                    pickerPending = true
                                    pickerError = null
                                    showLibraryListPicker = true
                                    coroutineScope.launch {
                                        runCatching {
                                            val snapshot = LibraryRepository.getMembershipSnapshot(libraryItem)
                                            val tabs = LibraryRepository.libraryListTabs(libraryItem)
                                            pickerTabs = tabs
                                            pickerMembership = tabs.associate { tab ->
                                                tab.key to (snapshot[tab.key] == true)
                                            }
                                        }.onFailure { error ->
                                            pickerError = error.message ?: getString(Res.string.trakt_lists_load_failed)
                                        }
                                        pickerPending = false
                                    }
                                },
                            ),
                            PosterZoomOverlayAction(
                                icon = if (isWatched) Icons.Default.CheckCircle else Icons.Default.CheckCircleOutline,
                                label = if (isWatched) {
                                    stringResource(Res.string.hero_mark_unwatched)
                                } else {
                                    stringResource(Res.string.hero_mark_watched)
                                },
                                onSelected = {
                                    coroutineScope.launch {
                                        WatchingActions.togglePosterWatched(preview)
                                    }
                                },
                            ),
                        ),
                        backdrop = posterOverlayBackdrop,
                        onDismissed = {
                            selectedPosterActionTarget = null
                            selectedPosterAnchor = null
                        },
                    )
                }
            }

            selectedContinueWatchingForActions?.let { item ->
                selectedContinueWatchingZoomAnchor?.let { anchor ->
                    key(item.videoId, anchor) {
                        val showManualPlayOption = canSelectContinueWatchingStreams(item)
                        val showDetailsOption = !item.hasNoDetailsPage()
                        NuvioPosterZoomActionOverlay(
                            imageUrl = cloudLibraryDisplayArtworkUrl(anchor.imageUrl ?: item.poster ?: item.imageUrl),
                            title = item.title,
                            subtitle = localizedContinueWatchingSubtitle(item),
                            blurred = item.shouldBlurContinueWatchingArtwork(
                                blurUnwatchedEpisodes = continueWatchingPreferencesUiState.blurNextUp,
                                useEpisodeThumbnails = continueWatchingPreferencesUiState.useEpisodeThumbnails,
                                artworkUrl = anchor.imageUrl ?: item.poster ?: item.imageUrl,
                            ),
                            depthSurface = NuvioCardDepthSurface.ContinueWatching,
                            anchor = anchor,
                            actions = buildList {
                                if (showDetailsOption) {
                                    add(
                                        PosterZoomOverlayAction(
                                            icon = Icons.Default.Info,
                                            label = stringResource(Res.string.cw_action_go_to_details),
                                            onSelected = {
                                                navController.navigate(item.toContinueWatchingDetailRoute())
                                            },
                                        ),
                                    )
                                }
                                if (showManualPlayOption) {
                                    add(
                                        PosterZoomOverlayAction(
                                            icon = Icons.Default.PlayArrow,
                                            label = stringResource(Res.string.play_manually),
                                            onSelected = { onContinueWatchingPlayManually(item) },
                                        ),
                                    )
                                }
                                if (!item.isNextUp && canPlayContinueWatching(item)) {
                                    add(
                                        PosterZoomOverlayAction(
                                            icon = Icons.Default.Replay,
                                            label = stringResource(Res.string.cw_action_start_from_beginning),
                                            onSelected = { onContinueWatchingStartFromBeginning(item) },
                                        ),
                                    )
                                }
                                if (item.canMarkWatched()) {
                                    add(
                                        PosterZoomOverlayAction(
                                            icon = Icons.Default.CheckCircle,
                                            label = stringResource(Res.string.hero_mark_watched),
                                            onSelected = { onContinueWatchingMarkWatched(item) },
                                        ),
                                    )
                                }
                                add(
                                    PosterZoomOverlayAction(
                                        icon = Icons.Default.DeleteOutline,
                                        label = stringResource(Res.string.cw_action_remove),
                                        isDestructive = true,
                                        onSelected = { onContinueWatchingRemove(item) },
                                    ),
                                )
                            },
                            backdrop = posterOverlayBackdrop,
                            onDismissed = {
                                selectedContinueWatchingForActions = null
                                selectedContinueWatchingZoomAnchor = null
                            },
                        )
                    }
                }
            }

            NuvioContinueWatchingActionSheet(
                item = selectedContinueWatchingForActions.takeIf { selectedContinueWatchingZoomAnchor == null },
                showManualPlayOption = selectedContinueWatchingForActions?.let(::canSelectContinueWatchingStreams) == true,
                showDetailsOption = selectedContinueWatchingForActions?.hasNoDetailsPage() != true,
                onDismiss = { selectedContinueWatchingForActions = null },
                onOpenDetails = {
                    selectedContinueWatchingForActions?.let { item ->
                        navController.navigate(item.toContinueWatchingDetailRoute())
                    }
                },
                onStartFromBeginning = selectedContinueWatchingForActions
                    ?.takeIf { !it.isNextUp && canPlayContinueWatching(it) }
                    ?.let { item -> { onContinueWatchingStartFromBeginning(item) } },
                onPlayManually = selectedContinueWatchingForActions
                    ?.let { item -> { onContinueWatchingPlayManually(item) } },
                onMarkWatched = selectedContinueWatchingForActions
                    ?.takeIf { it.canMarkWatched() }
                    ?.let { item -> { onContinueWatchingMarkWatched(item) } },
                onRemove = {
                    selectedContinueWatchingForActions?.let(onContinueWatchingRemove)
                },
            )

            TrackingListPickerDialog(
                visible = showLibraryListPicker,
                preferredProviderId = librarySourceMode.providerId,
                title = pickerTitle,
                tabs = pickerTabs,
                membership = pickerMembership,
                isPending = pickerPending,
                errorMessage = pickerError,
                onToggle = { listKey ->
                    pickerMembership = toggleTrackingLibraryMembership(
                        tabs = pickerTabs,
                        membership = pickerMembership,
                        key = listKey,
                    )
                },
                onDismiss = {
                    if (!pickerPending) {
                        showLibraryListPicker = false
                        pickerItem = null
                        pickerError = null
                    }
                },
                onSave = {
                    val item = pickerItem ?: return@TrackingListPickerDialog
                    coroutineScope.launch {
                        pickerPending = true
                        pickerError = null
                        val desiredMembership = pickerMembership.toMap()
                        val applyMembership: suspend (Set<TrackingProviderId>) ->
                            TrackingMembershipApplyResult = { confirmedProviders ->
                            LibraryRepository.applyMembershipChanges(
                                item = item,
                                desiredMembership = desiredMembership,
                                confirmedRemovalProviders = confirmedProviders,
                            )
                        }
                        val completeMembershipUpdate: suspend (TrackingMembershipApplyResult) -> Unit = { result ->
                            showTrackingMembershipRewriteFeedback(result)
                            showLibraryListPicker = false
                            pickerItem = null
                            pickerError = null
                        }
                        executeTrackingMembershipOperation(
                            operation = { applyMembership(emptySet()) },
                            onSuccess = { result ->
                                if (result.requiresRemovalConfirmation) {
                                    pendingTrackingRemoval = PendingTrackingMembershipRemoval(
                                        itemTitle = item.name,
                                        confirmations = result.requiredRemovalConfirmations,
                                        retry = applyMembership,
                                        onApplied = completeMembershipUpdate,
                                        onFailure = { error ->
                                            pickerError = error.message ?: trackingListsUpdateFailedMessage
                                        },
                                    )
                                } else {
                                    completeMembershipUpdate(result)
                                }
                            },
                            onFailure = { error ->
                                pickerError = error.message ?: trackingListsUpdateFailedMessage
                            },
                        )
                        pickerPending = false
                    }
                },
            )

            TrackingMembershipRemovalConfirmationHost(
                pending = pendingTrackingRemoval,
                onPendingChange = { pendingTrackingRemoval = it },
            )

            NuvioStatusModal(
                title = stringResource(Res.string.app_exit_title),
                message = stringResource(Res.string.app_exit_message),
                isVisible = showExitConfirmation,
                confirmText = stringResource(Res.string.action_yes),
                dismissText = stringResource(Res.string.action_no),
                onConfirm = {
                    showExitConfirmation = false
                    platformExitApp()
                },
                onDismiss = {
                    showExitConfirmation = false
                },
            )

            androidx.compose.animation.AnimatedVisibility(
                visibleState = launchOverlayState,
                enter = fadeIn(),
                exit = fadeOut(androidx.compose.animation.core.tween(400)),
            ) {
                AppLaunchOverlay(
                    profile = launchOverlayProfile,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (profileSwitchLoading) {
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(1200)
                    profileSwitchLoading = false
                }
            }

            NuvioFloatingPrompt(
                visible = resumePromptItem != null,
                imageUrl = resumePromptItem?.poster ?: resumePromptItem?.imageUrl,
                title = resumePromptItem?.title.orEmpty(),
                subtitle = resumePromptItem?.let { localizedContinueWatchingSubtitle(it) }.orEmpty(),
                progressFraction = resumePromptItem?.progressFraction ?: 0f,
                actionLabel = stringResource(Res.string.resume_prompt_action),
                onAction = {
                    val item = resumePromptItem ?: return@NuvioFloatingPrompt
                    resumePromptItem = null
                    openContinueWatching(item, false, false)
                },
                onDismiss = { resumePromptItem = null },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(15f),
            )

            if (folderAccessPromptVisible) {
                DialogSurface(
                    onDismissRequest = { folderAccessPromptVisible = false },
                    title = stringResource(Res.string.downloads_folder_access_lost_title),
                    message = stringResource(Res.string.downloads_folder_access_lost_message),
                ) {
                    DialogButtons {
                        DialogButton(
                            text = stringResource(Res.string.action_cancel),
                            onClick = { folderAccessPromptVisible = false },
                        )
                        DialogButton(
                            text = stringResource(Res.string.downloads_folder_access_lost_action),
                            onClick = {
                                folderAccessPromptVisible = false
                                folderPickerVisible = true
                            },
                            style = DialogButtonStyle.Primary,
                        )
                    }
                }
            }
            ArchivePromptHost()
            ArchivePeekHost()
            ArchiveBrowseHost(onPlay = { item, url, subtitles ->
                ArchiveBrowse.rememberSubtitles(url, subtitles)
                coroutineScope.launch { openDownloadedItemResolved(item, url) }
            })
            if (folderPickerVisible) {
                DownloadLocationPicker(
                    onLocationSelected = DownloadsSettingsRepository::setDownloadLocationUri,
                    onDismiss = { folderPickerVisible = false },
                )
            }

            NuvioToastHost(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(20f),
            )

            WebResolverHost.Content(modifier = Modifier.fillMaxSize().zIndex(30f))
            ForkShareLinkChooser(onDownload = { link -> ForkAddLinkRequests.offer(link); AppDeepLinkRepository.handleUrl(buildDownloadsDeepLinkUrl()) }) // fork:downloads:add-link

            }
        }
}

private fun AppRoute?.drawsUnderVerticalBar(selectedTab: AppScreenTab): Boolean =
    when (this) {
        is DetailRoute, is StreamRoute, is PlayerRoute -> true
        is TabsRoute -> selectedTab == AppScreenTab.Home || selectedTab == AppScreenTab.Library
        else -> false
    }

internal fun ContinueWatchingItem.toContinueWatchingDetailRoute(): DetailRoute =
    DetailRoute(
        type = parentMetaType,
        id = parentMetaId,
        title = title,
        episodeFocus = if (isNextUp) DetailEpisodeFocus(videoId, seasonNumber, episodeNumber) else null,
    )

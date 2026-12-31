package com.nuvio.app

import com.nuvio.app.features.settings.PreloadAppBrandWordmark
import com.nuvio.app.fork.ForkAppHooks
import com.nuvio.app.features.settings.ThemeSettingsRepository
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.DeviceSessionRegistration
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.sync.SyncManager
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.auth.AuthScreen
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.profiles.AvatarRepository
import com.nuvio.app.features.profiles.ProfileBiometricAuth
import com.nuvio.app.features.profiles.ProfileBiometricResult
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileEditScreen
import com.nuvio.app.features.profiles.restoredEditProfile
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileUnlockSession
import com.nuvio.app.features.profiles.RememberedStartup
import com.nuvio.app.features.profiles.rememberedStartup
import com.nuvio.app.features.profiles.shouldResetRestoredGate
import com.nuvio.app.features.profiles.ProfileSelectionScreen
import com.nuvio.app.features.profiles.profileAvatarImageUrl
import com.nuvio.app.navigation.AppRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.features.collection.CollectionSyncService
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository

private enum class AppGateScreen {
    Loading,
    Auth,
    ProfileSelection,
    ProfileEdit,
    Main,
}

// Keep roughly in step with AppLoadingContent's own entrance timeline (AppShellComponents.kt) —
// this is how long the profile-select transition overlay stays up at minimum, regardless of how
// quickly the real content underneath becomes ready. Two budgets: the tap→center flow's own
// entrance glide already takes ~550ms on its own, so it only needs a brief settle on top of that
// before the exit is allowed to start; the no-origin (native profile switcher) path instead plays
// a slower spring-bounce entrance and needs the longer runway to fully settle before being cut
// off — shortening it regressed into exactly that cut-off-mid-bounce glitch once before.
private const val ProfileTransitionMinDurationWithOriginMs = 650L
private const val ProfileTransitionMinDurationMs = 1000L

/**
 * Starts the repositories and sync observers that live as long as the app. They belong to the
 * app shell, not to the screens under [MainAppContent], so UI tests that mount the content
 * alone do not leave background observers running in the test JVM.
 */
@Composable
private fun StartAppRuntime() {
    remember {
        EpisodeReleaseNotificationsRepository.ensureLoaded()
        CollectionSyncService.startObserving()
        ProfileSettingsSync.startObserving()
    }
}

@Composable
internal fun AppGate() {
    PreloadAppBrandWordmark()
    LaunchedEffect(Unit) {
        InAppLogger.info("App", "Application started")
        AuthRepository.initialize()
    }

    LaunchedEffect(Unit) {
        InAppLogger.info("App/Runtime", "Starting network/profile/avatar services")
        NetworkStatusRepository.ensureStarted()
        MemberAccessRepository.ensureStarted()
        ProfileRepository.loadCachedProfiles()
        AvatarRepository.fetchAvatars()
    }

    val authState by AuthRepository.state.collectAsStateWithLifecycle()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val networkStatusUiState by remember {
        NetworkStatusRepository.uiState
    }.collectAsStateWithLifecycle()

    LaunchedEffect(authState) {
        DeviceSessionRegistration.registerIfAuthenticated(force = true)
    }

    val gateScope = rememberCoroutineScope()
    var gateScreen by rememberSaveable { mutableStateOf(AppGateScreen.Loading.name) }
    // A restored saved state can say Main in a fresh process where no profile was verified yet.
    remember {
        if (shouldResetRestoredGate(gateScreen == AppGateScreen.Main.name, ProfileUnlockSession.hasSelection)) {
            gateScreen = AppGateScreen.Loading.name
        }
    }
    var introHoldElapsed by rememberSaveable { mutableStateOf(false) }
    // fork:app:splash - upstream's animated splash decides when the intro is over; without motion the timer does
    val introAnimated = ForkAppHooks.introAnimationEnabled(gateScope)
    LaunchedEffect(Unit) {
        if (introAnimated) return@LaunchedEffect
        kotlinx.coroutines.delay(AppIntroMinDurationMs)
        introHoldElapsed = true
    }
    var editingProfile by remember { mutableStateOf<NuvioProfile?>(null) }
    // NuvioProfile is not saveable, so only its index survives recreation or process death.
    var editingProfileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var profileEditReturnScreen by rememberSaveable { mutableStateOf(AppGateScreen.ProfileSelection.name) }
    var startupUnlockProfileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var autoSkipProfileSelection by rememberSaveable { mutableStateOf(false) }
    var profileSelectionLoading by rememberSaveable { mutableStateOf(false) }
    var profileSelectionTransitionActive by rememberSaveable { mutableStateOf(false) }
    // The profile just tapped, shown bouncing into center on the transition overlay below
    // (Netflix-style) instead of the generic wordmark. Not `rememberSaveable`: NuvioProfile isn't
    // a saveable type, and this is purely a transient animation cue anyway.
    var transitioningProfile by remember { mutableStateOf<NuvioProfile?>(null) }
    // Where the tapped avatar sat on screen at the moment of the tap (window coordinates), so the
    // transition overlay can glide its emblem in from there instead of just appearing in place.
    // Null for transitions with no such originating tap (e.g. a profile picked outside the grid), in
    // which case the overlay falls back to its old drift-down-from-above entrance.
    var profileTransitionOrigin by remember { mutableStateOf<Offset?>(null) }
    // The main content usually becomes ready well before AppLoadingContent's entrance animation
    // finishes playing, since both start at the same moment a profile is picked — without this,
    // the transition overlay was torn down the instant content was ready, cutting the animation
    // off partway through instead of letting it play out. `contentReadyDuringTransition` records
    // that signal without acting on it immediately; the overlay only actually closes once that
    // AND the minimum duration below have both happened.
    var contentReadyDuringTransition by remember { mutableStateOf(false) }
    var profileTransitionMinDurationElapsed by remember { mutableStateOf(true) }
    // Set once both of the above are true, to play AppLoadingContent's exit-toward-the-Profile-tab
    // animation; only once *that* finishes does it actually close the overlay.
    var profileTransitionExiting by remember { mutableStateOf(false) }
    // Prevent profile sync/state updates from launching a second startup biometric prompt while the
    // first system prompt is still visible. The guard is transient and clears as soon as the attempt ends.
    var startupBiometricInProgress by remember { mutableStateOf(false) }

    // Resetting these three flags has to happen synchronously, in the very same recomposition
    // that flips `profileSelectionTransitionActive` on — not from a LaunchedEffect keyed on it,
    // which only runs *after* that recomposition. On a second/third profile switch, the previous
    // cycle leaves `profileTransitionExiting` (etc.) sitting at `true`; AppLoadingContent gets
    // freshly recomposed for the new cycle and, if it reads that stale `true` on its very first
    // frame, immediately plays its exit-and-close sequence instead of ever really appearing. This
    // was the exact bug reported: the animation worked once, then silently "didn't show" after.
    fun beginProfileTransition(profile: NuvioProfile, origin: Offset? = null) {
        profileTransitionMinDurationElapsed = false
        contentReadyDuringTransition = false
        profileTransitionExiting = false
        transitioningProfile = profile
        ThemeSettingsRepository.applyProfileTheme(profile.profileIndex)
        profileTransitionOrigin = origin
        profileSelectionLoading = true
        profileSelectionTransitionActive = true
    }

    fun afterProfilePreload(profile: NuvioProfile, select: () -> Unit) {
        gateScope.launch {
            ProfileRepository.preload(profile.profileIndex)
            if (transitioningProfile?.profileIndex != profile.profileIndex) return@launch
            select()
        }
    }

    LaunchedEffect(profileSelectionTransitionActive) {
        if (!profileSelectionTransitionActive) return@LaunchedEffect
        val minDuration = if (profileTransitionOrigin != null) {
            ProfileTransitionMinDurationWithOriginMs
        } else {
            ProfileTransitionMinDurationMs
        }
        kotlinx.coroutines.delay(minDuration)
        profileTransitionMinDurationElapsed = true
    }

    LaunchedEffect(contentReadyDuringTransition, profileTransitionMinDurationElapsed) {
        if (contentReadyDuringTransition && profileTransitionMinDurationElapsed) {
            profileTransitionExiting = true
        }
    }
    var skipProfileSelectionEnterAnimation by remember { mutableStateOf(false) }
    LaunchedEffect(profileSelectionTransitionActive) {
        if (!profileSelectionTransitionActive) return@LaunchedEffect
        kotlinx.coroutines.delay(20_000)
        profileSelectionLoading = false
        profileSelectionTransitionActive = false
    }

    fun rememberedStartupOf(profiles: List<NuvioProfile>): RememberedStartup {
        val currentProfileState = ProfileRepository.state.value
        return rememberedStartup(
            profiles = profiles,
            rememberLastProfileEnabled = currentProfileState.rememberLastProfileEnabled,
            hasEverSelectedProfile = currentProfileState.hasEverSelectedProfile,
            activeProfileIndex = ProfileRepository.activeProfileId,
        )
    }

    fun selectProfile(profile: NuvioProfile, sync: Boolean) {
        ProfileUnlockSession.markSelected() // fork:app:profile-gate (the fork called this from ProfileRepository.selectProfile)
        ProfileRepository.selectProfile(profile.profileIndex)
        if (sync) {
            SyncManager.pullAllForProfile(profile.profileIndex)
        }
    }

    suspend fun enterProfileGate(profiles: List<NuvioProfile>, syncOnEnter: Boolean) {
        profileSelectionLoading = false
        profileSelectionTransitionActive = false
        if (profiles.isEmpty()) {
            autoSkipProfileSelection = true
            gateScreen = AppGateScreen.ProfileSelection.name
            return
        }

        val startup = rememberedStartupOf(profiles)
        if (startup is RememberedStartup.Enter) {
            startupUnlockProfileIndex = null
            selectProfile(startup.profile, sync = syncOnEnter)
            gateScreen = AppGateScreen.Main.name
            autoSkipProfileSelection = false
            return
        }

        if (!startupBiometricInProgress && startup is RememberedStartup.Unlock) {
            val rememberedLockedProfile = startup.profile
            if (rememberedLockedProfile.profileIndex == 1) {
                startupBiometricInProgress = true
                try {
                    val biometricResult = try {
                        ProfileBiometricAuth.authenticate(1, rememberedLockedProfile.userId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A platform/storage exception is an authentication failure, never a bypass.
                        // Continue to the normal profile/PIN gate rather than leaving startup stuck.
                        ProfileBiometricResult.Failed
                    }
                    when (biometricResult) {
                        ProfileBiometricResult.Success -> {
                            selectProfile(rememberedLockedProfile, sync = syncOnEnter)
                            gateScreen = AppGateScreen.Main.name
                            autoSkipProfileSelection = false
                            return
                        }
                        ProfileBiometricResult.Invalidated -> Unit
                        ProfileBiometricResult.FallbackRequested,
                        ProfileBiometricResult.Cancelled,
                        ProfileBiometricResult.Unavailable,
                        ProfileBiometricResult.NotConfigured,
                        ProfileBiometricResult.Failed,
                        -> Unit
                    }
                } finally {
                    startupBiometricInProgress = false
                }
            }
        }

        autoSkipProfileSelection = true
        if (startup is RememberedStartup.Unlock) {
            // No biometric unlock (or it did not pass): go straight to the PIN entry of the remembered profile.
            if (!startupBiometricInProgress) startupUnlockProfileIndex = startup.profile.profileIndex
            gateScreen = AppGateScreen.ProfileSelection.name
            return
        }
        startupUnlockProfileIndex = null
        if (profiles.size == 1) {
            val onlyProfile = profiles.first()
            if (onlyProfile.pinEnabled) {
                gateScreen = AppGateScreen.ProfileSelection.name
                return
            }
            selectProfile(onlyProfile, sync = syncOnEnter)
            gateScreen = AppGateScreen.Main.name
            autoSkipProfileSelection = false
        } else {
            gateScreen = AppGateScreen.ProfileSelection.name
        }
    }

    LaunchedEffect(authState, networkStatusUiState.condition, profileState.profiles, introHoldElapsed) {
        if (!introHoldElapsed) return@LaunchedEffect
        val cachedProfiles = profileState.profiles
        val hasCachedProfileAccess =
            cachedProfiles.isNotEmpty() &&
                authState !is AuthState.Authenticated
        val allowCachedProfileAccess =
            hasCachedProfileAccess &&
                (
                    networkStatusUiState.condition != NetworkCondition.Online ||
                        gateScreen != AppGateScreen.Auth.name
                )

        when (authState) {
            is AuthState.Loading -> {
                if (hasCachedProfileAccess) {
                    enterProfileGate(cachedProfiles, syncOnEnter = false)
                } else {
                    gateScreen = AppGateScreen.Loading.name
                }
            }
            is AuthState.Unauthenticated -> {
                if (allowCachedProfileAccess) {
                    enterProfileGate(cachedProfiles, syncOnEnter = false)
                } else {
                    ProfileRepository.clearInMemory()
                    profileSelectionLoading = false
                    profileSelectionTransitionActive = false
                    gateScreen = AppGateScreen.Auth.name
                }
            }
            is AuthState.Authenticated -> {
                val authenticatedState = authState as AuthState.Authenticated
                ProfileRepository.ensureLoaded(authenticatedState.userId)
                if (gateScreen == AppGateScreen.Loading.name || gateScreen == AppGateScreen.Auth.name) {
                    enterProfileGate(ProfileRepository.state.value.profiles, syncOnEnter = true)
                }
            }
        }
    }

    LaunchedEffect((authState as? AuthState.Authenticated)?.userId) {
        val authenticatedState = authState as? AuthState.Authenticated ?: return@LaunchedEffect
        ProfileRepository.ensureLoaded(authenticatedState.userId)
        ProfileRepository.pullProfiles()
    }

    LaunchedEffect(
        gateScreen,
        autoSkipProfileSelection,
        profileState.profiles,
        profileState.hasEverSelectedProfile,
        profileState.rememberLastProfileEnabled,
        profileState.activeProfile?.profileIndex,
        profileState.activeProfile?.pinEnabled,
    ) {
        if (
            autoSkipProfileSelection &&
            gateScreen == AppGateScreen.ProfileSelection.name
        ) {
            when (val startup = rememberedStartupOf(profileState.profiles)) {
                is RememberedStartup.Enter -> {
                    startupUnlockProfileIndex = null
                    selectProfile(startup.profile, sync = true)
                    gateScreen = AppGateScreen.Main.name
                    autoSkipProfileSelection = false
                    return@LaunchedEffect
                }
                is RememberedStartup.Unlock -> {
                    if (!startupBiometricInProgress && startupUnlockProfileIndex == null) {
                        startupUnlockProfileIndex = startup.profile.profileIndex
                    }
                    return@LaunchedEffect
                }
                RememberedStartup.None -> Unit
            }

            if (profileState.profiles.size != 1) return@LaunchedEffect

            val onlyProfile = profileState.profiles.first()
            if (onlyProfile.pinEnabled) return@LaunchedEffect

            selectProfile(onlyProfile, sync = true)
            gateScreen = AppGateScreen.Main.name
            autoSkipProfileSelection = false
        }
    }

    LaunchedEffect(gateScreen) {
        // The startup PIN prompt belongs to the first profile screen only, not to a later profile switch.
        if (gateScreen != AppGateScreen.ProfileSelection.name) startupUnlockProfileIndex = null
    }

    val profileOverlayVisible =
        gateScreen == AppGateScreen.ProfileSelection.name || profileSelectionLoading
    val profileOverlayState = remember {
        MutableTransitionState(profileOverlayVisible)
    }
    profileOverlayState.targetState = profileOverlayVisible
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = gateScreen,
            label = "app_gate",
            transitionSpec = {
                (fadeIn(tween(400)) + scaleIn(tween(400), initialScale = 0.94f))
                    .togetherWith(fadeOut(tween(250)))
            },
        ) { currentGate ->
            when (currentGate) {
                AppGateScreen.Loading.name -> {
                    ForkAppHooks.AppIntro( // fork:app:splash
                        playAnimation = introAnimated && !introHoldElapsed,
                        onAnimationFinished = { introHoldElapsed = true },
                        modifier = Modifier.fillMaxSize(),
                        upstreamIntroPlayed = introAnimated,
                    )
                }
                AppGateScreen.Auth.name -> {
                    AuthScreen(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.nuvio.colors.background)
                            .padding(LocalVerticalBarPadding.current),
                    )
                }
                AppGateScreen.ProfileSelection.name -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.nuvio.colors.background),
                    )
                }
                AppGateScreen.ProfileEdit.name -> {
                    // After a restore the profile object is gone but its index is saved. Look it
                    // up again; without this the screen would open as an empty "Add profile" form.
                    val awaitingRestoredProfile = editingProfile == null && editingProfileIndex != null
                    LaunchedEffect(awaitingRestoredProfile, profileState.isLoaded, profileState.profiles) {
                        if (awaitingRestoredProfile && profileState.isLoaded) {
                            val restored = restoredEditProfile(editingProfileIndex, profileState.profiles)
                            if (restored != null) {
                                editingProfile = restored
                            } else {
                                editingProfileIndex = null
                                gateScreen = AppGateScreen.ProfileSelection.name
                            }
                        }
                    }
                    // A brand-new anonymous guest with no profiles yet lands here straight from
                    // "Continue Without Account" — creating a profile is mandatory before this
                    // point, so profileEditReturnScreen is ProfileSelection, but that screen has
                    // nothing to show them but the same "add a profile" prompt with no way out
                    // either. Cancelling out of profile creation in that specific situation should
                    // undo the guest choice and return to the login form, not loop back into it.
                    val returnFromProfileEdit = {
                        val isForcedGuestProfileCreation =
                            profileEditReturnScreen == AppGateScreen.ProfileSelection.name &&
                                profileState.profiles.isEmpty() &&
                                (authState as? AuthState.Authenticated)?.isAnonymous == true
                        if (isForcedGuestProfileCreation) {
                            gateScope.launch { AuthRepository.signOut() }
                        } else {
                            gateScreen = profileEditReturnScreen
                        }
                        Unit
                    }
                    PlatformBackHandler(enabled = gateScreen == AppGateScreen.ProfileEdit.name) {
                        returnFromProfileEdit()
                    }
                    if (awaitingRestoredProfile) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.nuvio.colors.background),
                        )
                    } else {
                        ProfileEditScreen(
                            profile = editingProfile,
                            onBack = returnFromProfileEdit,
                            onSaved = { gateScreen = profileEditReturnScreen },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                AppGateScreen.Main.name -> {
                    StartAppRuntime()
                    MainAppContent(
                        showLaunchOverlay = !profileSelectionLoading,
                        onRootContentReady = { ready ->
                            if (ready) {
                                contentReadyDuringTransition = true
                            }
                        },
                        onSwitchProfile = {
                            autoSkipProfileSelection = false
                            profileSelectionLoading = false
                            profileSelectionTransitionActive = false
                            skipProfileSelectionEnterAnimation = false
                            gateScreen = AppGateScreen.ProfileSelection.name
                        },
                    )
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visibleState = profileOverlayState,
            enter = if (skipProfileSelectionEnterAnimation) {
                androidx.compose.animation.EnterTransition.None
            } else {
                fadeIn(tween(400))
            },
            exit = fadeOut(tween(400)),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(NuvioTokens.Z.dialog),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                val onBack: (() -> Unit)? = if (!autoSkipProfileSelection) {
                    {
                        skipProfileSelectionEnterAnimation = false
                        gateScreen = AppGateScreen.Main.name
                    }
                } else {
                    null
                }
                PlatformBackHandler(
                    enabled = gateScreen == AppGateScreen.ProfileSelection.name && !profileSelectionLoading,
                ) {
                    onBack?.invoke()
                }
                ProfileSelectionScreen(
                    onProfileSelected = { profile, tapCenter ->
                        if (
                            !profileSelectionLoading &&
                            (autoSkipProfileSelection || profile.profileIndex != ProfileRepository.state.value.activeProfile?.profileIndex)
                        ) {
                            startupUnlockProfileIndex = null
                            beginProfileTransition(profile, tapCenter.takeIf { it.isSpecified })
                            skipProfileSelectionEnterAnimation = false
                            afterProfilePreload(profile) {
                                selectProfile(
                                    profile = profile,
                                    sync = authState is AuthState.Authenticated,
                                )
                                gateScreen = AppGateScreen.Main.name
                            }
                        }
                    },
                    onEditProfile = { profile ->
                        editingProfile = profile
                        editingProfileIndex = profile.profileIndex
                        skipProfileSelectionEnterAnimation = false
                        profileEditReturnScreen = AppGateScreen.ProfileSelection.name
                        gateScreen = AppGateScreen.ProfileEdit.name
                    },
                    onAddProfile = {
                        editingProfile = null
                        editingProfileIndex = null
                        skipProfileSelectionEnterAnimation = false
                        profileEditReturnScreen = AppGateScreen.ProfileSelection.name
                        gateScreen = AppGateScreen.ProfileEdit.name
                    },
                    onSignInWithAccount = if ((authState as? AuthState.Authenticated)?.isAnonymous == true) {
                        { gateScope.launch { AuthRepository.signOut() } }
                    } else {
                        null
                    },
                    startupUnlockProfileIndex = startupUnlockProfileIndex,
                    interactionEnabled = !profileSelectionLoading,
                    onBack = onBack,
                    activeProfileIndex = if (autoSkipProfileSelection) null else profileState.activeProfile?.profileIndex,
                    // Also gated on `gateScreen`, not just `profileSelectionTransitionActive`:
                    // `onExitFinished` below resets that flag to false the moment
                    // AppLoadingContent's exit glide finishes, which — with no other guard — made
                    // this flip back to true and fade the profile grid back in for a frame while
                    // the overlay Box around all of this was *also* fading out underneath it
                    // (profileOverlayVisible, driven by profileSelectionLoading), reading as a
                    // flicker of the profile-select screen right before the tab bar appeared.
                    // Once `gateScreen` has moved on to Main there's no legitimate reason for this
                    // content to ever reappear, regardless of what the transition flag does next.
                    contentVisible = !profileSelectionTransitionActive &&
                        gateScreen != AppGateScreen.Main.name,
                    modifier = Modifier.fillMaxSize(),
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = profileSelectionTransitionActive,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(450)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    AppLoadingContent(
                        modifier = Modifier.fillMaxSize(),
                        profile = transitioningProfile,
                        entryOrigin = profileTransitionOrigin,
                        exitTowardProfileTab = profileTransitionExiting,
                        onExitFinished = {
                            profileSelectionLoading = false
                            profileSelectionTransitionActive = false
                        },
                    )
                }
            }
        }
    }
}

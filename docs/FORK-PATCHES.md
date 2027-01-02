# Fork patches on top of upstream NuvioMobile 1.1.0

Map for the next upstream merge. Nuvio 4.4.0 = official 1.1.0 as is, plus the fork overlay. Rules (from the overlay design):
- Fork-only files stay fork-only (features/rclone, browser, archive, cloudsec, sims, ...).
- A touch of an upstream file is one line (or a small block) calling a `Fork<Area>Hooks` function, marked with a trailing
  `// fork:<area>:<name>` comment. To list every touch: `git grep -n "// fork:"`.
- When upstream changes a marked line, keep upstream's change and re-attach the hook; drop the hook if upstream now does the same.
- Dropped fork features (upstream does it) are listed per area below with the upstream evidence.
- Strings live in values*/strings_fork_<area>.xml (strings_browser.xml etc.).

## Integration notes (4.4.0)
- Tests adapted to upstream's equivalents: AddonMergeTest, AddonDuplicateMergeTest and customAddonName tests (upstream edit log + ManagedAddon.displayTitle; AddonEditTest got the replaced-URL case), TraktPendingSyncTest tombstone tests (upstream TraktTrackingProgressProvider.applyOptimisticRemoval, TraktSimTest), TraktWatchedSyncAdapterTest (single-status traktHistoryPushFailed; anime remap is local now), NextUpEpisodeFocusTest (new play-action params).
- iOS DownloadsPlatformDownloader.ios.kt: the fork's file (own torrent engine hand-off, resume validators, folder bookmarks, background session); upstream's iOS torrent background-task pause not taken.
- Home hero (fork:home:hero-*): features/fork/ForkHomeHeroHooks.kt (card style + in-app trailer, default off), settings rows in features/settings/ForkHomeHeroSettings.kt (hook `forkHomeHeroSettings` in HomescreenSettingsPage), HomeScreen passes `forkHero = ForkHomeHeroHooks.config()`. Card style shows the bare artwork with the page dots under the card, as in 4.3.1 (hero-dots), and its loading skeleton is the same card (hero-skeleton).


## App shell (O6)

Shell files were 3-way merged (base c03674b00, ours c77522a94, theirs up-1.1.0); fork compose shell wins conflicts.
- hero-trailer: ForkAppHooks.stopHeroTrailer (fork/ForkAppHooks.kt); used by MainAppContent, AppMemoryRelief. O2 sets it.
- profile-gate: AppGate.selectProfile, ProfileSelectionRouting (ProfileUnlockSession etc.), ProfileBiometricAuth* restored.
- detail-episode: Routes.kt initialSeasonNumber/initialEpisodeNumber + DetailsDestinations mapping.
- details-extras: DetailsDestinations passes onPlayExternally/onPlayFromStart (and MoreLikeThis) to MetaDetailsScreen, whose fork params (`// fork:streams:play-actions`) feed the Details action menu.
- poster-zoom-backdrop: PosterZoomActionOverlay takes hazeState or backdrop.
- haze: build.gradle.kts haze 1.7.3 for upstream screens.
- cleaner: LocalAccountDataCleaner uses CloudLibraryRepository.clearLocalState().
- wordmark: PreloadAppBrandWordmark wrapper. addon-stale, collection-unreadable, flush-dirty, p2p-memory, addon-lock: restored small fork pieces.
- Restored upstream native files (unused by compose shell): NativeBottomSheet*, NativeTabBridge*, AppGateController, GlassBar*; icons vendored under commonMain/androidx/compose/material/icons.
- Swift player files (MPVPlayerBridge, MetalLayer, PiP) = ours.

## Player (O1)

Method: not hand-written hooks. Each fork file was re-merged 3-way (base c03674b00, fork c77522a94, official up-1.1.0), so every
non-overlapping fork hunk came back in place; only the ~170 overlapping hunks were resolved by hand. Hook functions live in
features/fork/ForkPlayerHooks.kt. Consequence for the next upstream merge: these upstream files carry fork code inline
(same as before 1.1.0): PlayerControls, PlayerControlActions, PlayerPlaybackOverlays, PlayerScreenContent, PlayerScreenRuntime{Effects,
PlaybackActions,SourceActions,State,Ui,ServerTracks,Chapters,SubtitleActions}, PlayerSettings{Repository,Storage(+android,ios)},
PlayerStreamsRepository, PlayerNextEpisodeAutoPlay, StyledSubtitle, SubtitleStylePanel, SubtitleFonts, skip/{SkipIntroApi,Button,
Repository,SimklIdResolver,PlayerNextEpisodeRules}, PlayerEngine.android, PlayerPlatformEffects.android.
Marked single-line touches (`// fork:player:<name>`):
- ended-early (Effects: ForkPlayerHooks.onEndedEarly) | placeholder-resume (SourceActions x4) | auto-subtitle + rclone-subtitle (SubtitleSync)
- in-season-only (AutoPlay x3) | skip-cache-lock, episode-intervals, aniskip-length (SkipIntroRepository) | release-time, movie-recommendation (Rules)
- incognito (ExternalPlaybackProgress) | snapshot-args (PlayerEngine.android)
Restored from official because the fork had reverted them and 1.1.0 code needs them: VodCache*, PlatformExoPlayback*, PlaybackBufferSettings,
NuvioExoPlayerPerformanceHelper, BufferedReadDataSource, IosVideoSettingsModal, PlayerPictureInPictureManager.android (PipRemoteActionReceiver,
registerTogglePlaybackCallback), NotoSans-Regular.ttf (iOS font; Xcode project entry = O6).

## Streams, details, home, calendar (O2)


Hook files (fork-only, features/streams/): ForkStreamModels.kt (own-source split, season scope, SmartAutoPlaySearch),
ForkStreamsUi.kt (other-seasons row, retry rows, pinned-first, search field/result, displayName). No ForkStreamsHooks.kt
object was needed; these two files play that role. Line numbers are at the part/ovl-2 head (4cdaebbda plus follow-up).

| File:line | Marker | Why |
|---|---|---|
| streams/StreamModels.kt:4,9,59,152,247,382-386 | fork:streams:models | p2p trackers, @Transient otherSeason, audioDelayMs, smartAutoPlaySearch/showOtherSeasons, season scope combined with upstream chipGroups |
| streams/StreamBadgePresentation.kt:31 | fork:streams:applyToStreams | applyToStreams(streams, rules) used by O1 player |
| streams/StreamBadgeSettingsRepository.kt:23,54,74,168,219,244 | fork:streams:search | showStreamSearch setting |
| streams/StreamsScreen.kt (60 hunks) | fork:streams:download-meta, archive-pick, download-load, stream-search, memory-relief, download-actions, stream-actions, glass-backdrop, search-field, smart-streams, language-unlisted, party-autoplay, pinned-first, list-header, empty-tab, other-seasons, pinned-sections, smart-sorted, source-header, downloaded-copy, pin-sheet, pin-action, download-action | language chips + unlisted row, own sources, pin, search, other seasons, retry, long-press download, archive pick, glass; list helpers live in ForkStreamsUi.kt. Marker is on the first added line of each hunk; import hunks are not marked |
| streams/ProviderFilterRow.kt (10 hunks) | fork:streams:provider-tabs, pinned-chips, filter-chip, glass-chip, pin-gesture | chipGroups().providerTabs(keepEmptyTabs), pinned chips + long-press pin, internal FilterChip |
| streams/StreamCard.kt (13 hunks) | fork:streams:downloaded-copy, glass-card, glass-text, last-used-badge | LocalDownloadedStream, LocalLastUsedStream, glass tint |
| streams/StreamsRepository.kt (39 hunks) | fork:streams:resume-after-cancel, smart-autoplay, downloaded-rclone-groups, downloaded-only-empty, anime-matcher, season-scope, rclone-head-start, retry, rclone-source | rclone/downloaded sources, smart autoplay, retry, season mark |
| details/MetaDetailsModels.kt:11-118 | fork:streams:details-models | tvdbId, released, budget, revenue, moreLikeThisHasMore, episode ratings |
| details/MetaDetailsParser.kt:37-493 | fork:streams:details-parser | lenient JsonPrimitive reads, alt imdb keys, tvdbId, released |
| details/MetaDetailsRepository.kt (unmarked) | - | parallel fetchFirstAvailableMeta, stale-load guard |
| details/components/DetailActionButtons.kt:76 | fork:streams:library-icon | library icon painter |
| details/components/DetailSeriesContent.kt:143,454,892-897 | fork:streams:episode-* | download badge, user rating, navigator params (defaults keep upstream call sites compiling) |
| calendar/CalendarRepository.kt:383 | fork:streams:calendar-save | save under loadMutex (6cfdc9265) |
| watching/domain/WatchingPolicies.kt:64 | fork:watching:threshold | user threshold as fallback behind upstream completionFraction |
| watchprogress/WatchProgressModels.kt | (unmarked) | threshold getter from WatchedThresholdSettings; outroStartMs removed |
| home/components/PosterGrid.kt, HomePosterCard.kt (unmarked) | - | selection/dim, release badge, placeholder glyph (needs NuvioPosterCard params: NEED bucket 4) |

### Round 2 additions (hooks in features/fork/ForkStreamsHooks.kt, package com.nuvio.app.fork)
| File:line | Marker | Why |
|---|---|---|
| details/MetaDetailsScreen.kt (import, `forkEpisodeHost`, `forkEpisodes =` arg, `addLazyEpisodeListItems` head, `forkEmittedItems` counter) | fork:streams:episode-navigator | list episode style uses the navigator (sticky search / go-to / sort bar, jump highlight) through ForkStreamsHooks.episodeNavigatorList; returns 0 when host is null so upstream list stays |
| details/MetaDetailsScreen.kt (LaunchedEffect key + `withHeroTrailerDelay`) | fork:streams:trailer-delay | Settings > Meta screen "hero trailer start delay" (setting exists, upstream screen ignored it) |
| details/MetaDetailsScreen.kt (`rcloneDetailRows` before the bottom spacer) | fork:streams:rclone-rows | "Not this?" and "Download all" rows on rclone titles |
| details/MetaDetailsScreen.kt (`forkDetailActions`, LocalDetailActions provider, BatchDownloadHost) + components/DetailActionButtons.kt (`extraActions`, `addAll`) | fork:streams:detail-actions | Download action in upstream's action menu (batch season download); upstream never opened BatchDownloadDialog |
| details/MetaDetailsScreen.kt (`forkGlassHeader`, backdrop source on content box, DetailHeaderOverlay param) + components/DetailFloatingHeader.kt (`glassBackdrop`) | fork:streams:header-glass | glass floating header in Cinematic mode (5fedbcda7); upstream native-nav/iOS header code kept |
| home/HomeScreen.kt (`canonicalSeedContentId`, `seeds`, `dropNextUpItemsClaimedByOtherSeries`) | fork:streams:next-up-dedupe | Simkl multi-season anime shown once in Next Up (3a7be7009, not in upstream 1.1.0) |
| home/HomeScreen.kt + home/components/HomeHeroSection.kt (`onActiveArtworkChange`) | fork:streams:home-dynamic-bg | DynamicArtworkBackground behind Home, tinted by the active hero banner |
| androidx/compose/material/icons/filled/Stop.kt | (new vendored icon) | upstream DetailActionButtons shuffle-stop icon; extended icons are excluded in build.gradle.kts |
| details/components/DetailMetaInfo.kt | fork:streams:release-label, genres-row | file is upstream's 1.1.0 again (rating chip in the meta row came back); fork keeps premiere release label and genres in the meta row |
| details/components/DetailSeriesContent.kt | fork:streams:episode-navigator (selectedSeason/onSeasonSelected now optional + local fallback), fork:streams:episode-ratings (your rating via upstream rememberRatingState; features/ratings is gone) | season shared with the navigator; episode cards show the rating from upstream's tracking ratings |
| details/HeroTrailerAudioState.kt | fork:streams:trailer-surface | per-surface mute state (Home/Details) keeps upstream's no-argument `muted` / `toggleMuted()` for Details |
| details/MetaDetailsScreen.kt | fork:streams:tablet-viewport, trailer-unmuted | TabletDetailHero.viewportHeight (fork param) filled from the screen height; "start unmuted" setting |

## Library, discover, cloud (O3)

Every touch of an upstream file, with its marker. Hooks live in `features/fork/ForkLibraryHooks.kt` (package com.nuvio.app.fork);
fork-only helpers sit beside it (LibraryForkSupport.kt, LibraryDownloadedTab.kt, LibraryForkContent.kt, cloud/CloudLibraryForkSupport.kt,
home/components/ForkPosterGrid.kt). Grep `fork:library:` for all of them.

| upstream file | marker | what | why |
|---|---|---|---|
| library/LibraryRepository.kt | fork:library:payload-decode | completeLoadFromDisk decodes row by row via ForkLibraryHooks.decodePayload (side backup of unreadable rows) | one bad row must not drop the library |
| | fork:library:retry-pending-push | after pullLibraryDelta retry a pending push | offline/interrupted push |
| | fork:library:local-only-ids | pushToServer filters with syncableToServer()/syncableKeysToServer() | server + rclone ids never sync |
| | fork:library:server-item | `isServerItem` private -> internal | LibraryTrackerMirror reads it |
| | fork:library:tracker-mirror | mirrorToTrackers after local save, onLibraryLoaded (one-time copy), localItemsSnapshot() | Trakt/Simkl mirror (settings flags wired by O4) |
| library/LibraryScreen.kt | fork:library:downloaded-tab | LibraryViewMode private enum removed (public one in LibraryDisplaySettings has Downloaded); `uiState` shadowed by DownloadedTab state; `showsLibrarySections` guards; Downloaded chip; title; empty texts; click/long-click/active-download params into librarySections + vertical grid; dialogs | Downloaded tab |
| | fork:library:browser-icon | ForkLibraryHooks.BrowserButton before Downloads button; params onBrowserClick, onOpenDownload | globe icon |
| | fork:library:rclone-link | params onConnectRcloneClick; rclone.Row(this) above Cloud content; title when rclone is configured | Cloud tab rclone row |
| | fork:library:tracker-sources | `else ->` branches of the LibrarySourceMode whens (AniList, WeTrakr, PublicMetaDB) | upstream whens are not exhaustive for our modes |
| home/components/PosterGrid.kt | fork:library:poster-grid | PosterGridRow params selectedIds/dimmedIds/cellOverride; tile isSelected + ForkPosterGridDecor (glyph, tick, release badge); blank release info = none | cloud + download cards |
| cloud/CloudLibraryRepository.kt | fork:library:cloud-cache | restore cached list, keep items when a provider fails, save cache | debrid cloud list at once |

Dropped (with evidence): see ~/claude-tmp/up110/OVL-3.md.

## Sync, Trakt, profiles (O4)

- TraktScrobbleRepository.kt: rclone-ids, anime-ids, stop-queue (-> ForkSyncHooks.traktUsable*/animeImdbReference/traktStopFailed/Delivered/RetryDelayMs)
- TraktHistoryService.kt: removal-queue, push-retry
- TraktSyncRepository.kt: replay-pending (end of refresh)
- TraktAuthRepository.kt: pending-clear in clearLocalState; device-code/PKCE auth applied from fork diff (trakt-device-code)
- TraktLibraryStorage.kt + android/ios actuals: pending-storage
- TraktSettingsRepository.kt, TrackingSettings.kt: library-mirror
- TrackingProvider.kt: tracker-ids (ANILIST, WETRAKR, PUBLICMETADB)
- TrackingProviderBootstrap.kt: extra-trackers, install
- AniList/WeTrakr/PublicMetaDb tracker files: rating-adapter
- TraktWatchedSyncAdapter.kt: history-items
- MdbListTrackingWrites.kt, MdbListWatchedSyncAdapter.kt: anime-ids
- TraktEpisodeMappingService.kt: no-empty-cache, flight-cleanup
- TrackingProviderCards.kt, TrackingSettingsPage.kt: fork diff (device-code sheet, extra provider cards, mirror section, copy-now -> ForkLibraryHooks)
- ProfileRepository.kt: restore-active-profile (restoreActiveProfileFromCache)
- SyncManager.kt: refreshFromServer -> pullFromServer
- Restored from base: ProfileBiometricAuth (common/android/ios), ProfileSelectionScreen (O6 version)
Unmarked fork auto-merges kept: TrackingMedia/Reads/Sources rclone lines, Trakt/Simkl auth edits.
Fork-only: ForkSyncHooks, TraktPendingQueue, TraktCloudMarks, ForkTrackingRatings, ForkRatingAdapter.

## Downloads, addons, plugins, settings (O5)

Merge into docs/FORK-PATCHES.md. Marker format `// fork:services:<name>`. New fork file: features/fork/ForkServicesHooks.kt.

### Whole-file overlays (3-way merge of the fork diff onto official 1.1.0; upstream's delta there is small, so a hook per line was not possible)
These files are upstream files carrying the fork's downloads feature. On the next upstream merge expect conflicts here first:
- commonMain/features/downloads/DownloadsModels.kt (DownloadItem.torrent + torrentSource alias getter, archive/extract fields, smart downloads, status counts, P2pDisabled name kept from upstream)
- commonMain/features/downloads/DownloadsRepository.kt (enqueueFromUrl, archivePick, cloud/rclone, auto-extract, queue watchdog, torrent metadata prefetch, multi-profile ownership)
- commonMain/features/downloads/DownloadRows.kt (QualityPill/MetaLine/StatusParts rows, upstream's seeds/peers line re-added: `fork:services:torrent-peers`)
- androidMain/features/downloads/AndroidDownloadScheduler.kt, AndroidTorrentDownload.kt (fork torrent engine path; upstream's DownloadTorrentTransfer.kt stays unused)
- fullCommonMain/features/plugins/PluginRepository.kt (scraper state overrides + sync state; upstream's refreshLock/refreshSession guard kept, fork's lock kept too)

### Hooks (file : marker : why)
- features/addons/AddonRepository.kt : addon-replace (pendingReplacement, replaceAddon in place, UpdateExisting result), addon-deeplink (pendingDeepLinkInstall), refreshFromServer = pullFromServer. Upstream's AddonSync pending-edit log is used as is.
- fullCommonMain/.../PluginSettingsDialog.kt : plugin-password (isPassword masks the field)
- androidMain/features/p2p/P2pStreamingEngine.android.kt : engine-internal (requireContext, memoryStorageCapacityBytes private -> internal for TorrentDownloadEngine)
- commonMain/features/settings/SettingsScreen.kt : settings-header (showInternalHeader); the upstream params initialPageName/onNavigatePage/onExternalBack are back next to the fork's onEditProfile/onPosterClick/onWhatsNewClick
- commonMain/features/settings/SupportersContributorsPage.kt : safe-open-link (runCatching around openUri)
- commonMain/features/settings/HomescreenSettingsPage.kt : row-placement (fork menu in SettingsComponents needs onRowPlacementChange)
- commonMain/features/settings/ProfileInsightsSettingsPage.kt, AdvancedSettingsPage.kt : insights-upcoming (library release schedule is gone upstream; ForkServicesHooks reads CalendarRepository)
- commonMain/features/downloads/DownloadTorrentSource.kt : torrent-helpers (fork file; the DownloadTorrentSource class itself is upstream's, in DownloadsModels)
- ci/engine/0001-peer-discovery.patch : rebased to engine v0.1.9 (only the user-agent context line changed; `git apply --check` passes on v0.1.9)

## Integration fixes (4.4.0, test-driven)

Each change below was made to satisfy a failing test or a lost fork behaviour; markers are `// fork:<area>:<name>`.
- home:hero-portrait (HomeHeroSection via ForkHomeHeroHooks.portraitHeroHeight): portrait hero height = width x 1.5.
- library:tolerant-decode (LibraryStoragePayload.kt): reads `snapshotVersion` with `intOrNull`.
- services:retry-after-cap (BackendRateLimit.kt): the 30 s cap sits at the two backend call sites; Trakt's activity limit keeps the full Retry-After.
- streams:usenet-resolution (NewznabProtocol.kt, StreamRankingEngine.kt): fork 544085bd5 (resolution tag, `cam` needs a separator) re-applied after upstream moved the file to commonMain.
- services:addon-merge (features/fork/ForkAddonMerge.kt, AddonRepository.applyRows): `customAddonName` and `mergeDuplicateAddons` back with their tests; the pull plan is ForkAddonSync.kt (fork:services:addon-sync). With a queued edit the server list plus the edit decides; the dirty flag and the never-synced migration only cover a device without a queue; a clean pull saves the synced baseline.
- player:sidecar-restore (PlayerEngine.android.kt): a rebuild that keeps the loaded subtitle cues (decoder fallback) does not start the sidecar download again.
- player: PlayerCastBridge hands the wrapped controller to the sink on the first bind (the surface can report it before the SideEffect that binds the sink).
- streams:episode-navigator (MetaDetailsScreen.kt): the focus scroll counts the navigator's sticky bar item; the list opens on the focused episode's season.
- trakt:partial-failure / trakt:list-isolation: a skipped part or list keeps its old data and is now reported through `errorMessage` (TraktSyncEngine.partialFailure, TraktLibraryRepository.listFailure).
- trakt:batch-removal: `removePlayback` returns whether it removed anything; the batch refreshes afterwards only then, so a failed delete is replayed by the next refresh instead of at once.
- player:heuristic-tail: the card for a short heuristic tail shows at the user's trigger point (1.1.0's b6bd7bf02 waits for the outro end); PlayerNextEpisodeRulesTest and NextEpisodeCountdownTest assert the fork rule.

### Test adaptations (delete only with a DROP and an upstream sha)
- TraktPendingSyncTest tombstone tests removed: DROP T2 (OVL-4), upstream TraktTrackingProgressProvider.applyOptimisticRemoval/isRemoved from 390b20b5e; covered by TraktSimTest.removed_continue_watching_card_stays_gone_while_a_stale_refresh_lands.
- TraktWatchedSyncAdapterTest remapStatus cases removed: anime remap is local through TrackingAnimeIdMapper (OVL-4).
- TraktLibraryPersistenceTest: a payload without a version is migrated (fork:trakt:cache-migrate); an unknown version is ignored.
- TraktSimTest: a clock past the 10 s forced-refresh dedupe, the in-memory rclone index store, and a retry while a leftover refresh holds the gate.

## part/up110-fix (audit fixes)
# FORK-PATCHES-fix (part/up110-fix 27d71eeb2): touches of upstream files, markers `// fork:<area>:<name>`
- ProfileRepository.kt: selectProfile -> `fork:sync:profile-reload` (ForkSyncHooks.profileSelected: Anime/StreamLanguage/Party/Pinned/LiveTv/CwCardDisplay reload); deleteProfile x2 -> `fork:sync:profile-delete` (tracker logins, lockout state, fallback profile); verifyPinLocally + rememberVerifiedPin -> `fork:sync:pin-throttle` (ProfilePinLockout in profiles/ForkProfileLock.kt, uses ProfilePinThrottle + BootUptime).
- ProfileEditScreen.kt: `fork:sync:edit-gate` (PIN/biometric before a locked profile opens), `fork:sync:change-pin` (Change PIN button).
- ProfileSettingsSync.kt: `fork:sync:plugin-sync` (signature flow, export, apply, plugin_settings field), `fork:sync:dirty-marker` (unsynced-edit marker, push before pull, lastSyncedSignature as field), `fork:sync:empty-blob`.
- TrackingSettingsPage.kt: `fork:sync:rating-sources` (AniList/WeTrakr/PublicMetaDB in the Ratings picker; options in settings/ForkRatingSourceOptions.kt).
- AddonRepository.kt: refreshAddon -> `fork:services:manifest-retry` (withAddonRequestRetry 20 s x3).
- EmbyProvider.kt: downloadEndpoint -> `fork:services:emby-version` (MediaSourceId).
- P2pStreamingEngine.android.kt: ensureEngine(fitStorage) x2 -> `fork:services:p2p-storage` (androidMain/.../ForkP2pStorage.kt).
- FolderDetailRepository.kt: selectTab -> `fork:library:folder-tab-atomic`.
- LibraryScreen.kt: `fork:library:release-info` (ForkLibraryHooks.rememberHydratedReleaseInfo).
- DetailActionButtons.kt: library icon back to upstream (e8dc38deb), fork marker `fork:streams:library-icon` removed; `fork:streams:play-progress` (ForkStreamsHooks.PlayProgressBar). MetaDetailsScreen.kt: `fork:streams:trailer-action`, `fork:streams:play-progress`.
- AppGate.kt: Loading screen -> `fork:app:splash` (ForkAppHooks.AppIntro plays upstream's LaunchAnimation, then the fork gate; timer only when animations are off).
- iosApp Player/MetalLayer.swift, MPVPlayerBridge.swift: upstream db85c07fa + 5d76c8a04 merged by hand into the fork's applyOnMain layer (preferredDrawableSize clamp kept; framebufferOnly stays ours).

## part/up110-fix2
# FORK-PATCHES-fix2 (part/up110-fix2): touches of upstream files, markers `// fork:<area>:<name>`
- ProfileRepository.kt: updateProfile/deleteProfile return Boolean -> `fork:profiles:save-result`; deleteProfile passes the userId to `fork:sync:profile-delete` (now also drops the biometric key); clearPin -> `fork:sync:pin-cleared` (ForkSyncHooks.pinCleared: removes verifier + biometric key, message `profile_pin_clear_cleanup_failed` when unconfirmed).
- ProfileEditScreen.kt: `fork:profiles:biometric` (ForkProfileBiometricSection, profiles/ForkProfileEditExtras.kt), `fork:profiles:background-url` (custom background URL card + validation), `fork:profiles:save-result` (failed save/delete keeps the editor open with an error), `fork:profiles:pin-notice`, `fork:profiles:confirm-pin` (PinSetupDialog: enter new PIN twice).
- ProfilePinCache.kt: salt from ProfilePinCrypto.secureRandomBytes -> `fork:profiles:secure-salt`. ProfilePinCacheStorage / ProfilePinCrypto (common expect, android, ios actuals): whole files restored from 8b03ed8ef (Keystore AES-GCM, Keychain, CSPRNG); removePayload returns Boolean.
- HomescreenSettingsPage.kt catalogsSettingsContent + SettingsScreen.kt x2 + SettingsFullScreenPages.kt: `fork:settings:hidden-rows` (hidden rows section, expand state).
- MetaDetailsScreen.kt: `fork:streams:rating-map` (ForkStreamsHooks.episodeRatingMapItem), `fork:streams:title-accent` (TitleAccentBoxWithConstraints), `fork:library:save-target` (ForkLibraryHooks.saveTarget), `fork:tracking:season-rating` (season rating in the season action sheet).
- EpisodeWatchedActionSheet.kt SeasonWatchedActionSheet; TrackingMedia.kt (ratingSeason); TrackingRatings.kt (supportsSeasonRatings guard, key); ForkRatingAdapter.kt: `fork:tracking:season-rating`.
- TraktLibraryRepository.kt getJsonResponse -> `fork:sync:get-retry` (traktGetWithRetry). ProfileSettingsSync.kt pull -> `fork:sync:pull-failure` (rethrow, sign out on invalid session).

## part/up110-fix3 and notif-scroll
See FIX3-440.md in the integration notes; markers: fork:player:rating, fork:services:addon-sync, fork:services:addon-url-redaction, fork:trakt:partial-failure, fork:trakt:list-isolation, fork:trakt:cache-migrate, fork:trakt:batch-removal, fork:trakt:watched-threshold, fork:trakt:defer-playback, fork:player:heuristic-tail, fork:streams:episode-scroll, ForkNscHooks (download banner, scroll back to the played stream, DownloadItem.sourceStreamKey).

- home:hero-dots (HomeHeroSection wraps its body in ForkHomeHeroHooks.CardDots; the inner dots are skipped in card style) and home:hero-skeleton (HomeSkeletonLoading.HomeSkeletonHero calls ForkHomeHeroHooks.SkeletonCard first; HomeScreen passes forkHero).

## 4.4.0 final-review fixes (part/up110-fix4)
- services:addon-fold (AddonRepository.refreshAddon / replaceAddon -> foldDuplicates, ForkAddonMerge.foldDuplicateAddons): addons sharing a manifest id fold again; the dropped URL gets a Remove edit (and the kept one an Install) so the server's list folds too.
- streams:details-tint (details/MetaDetailsScreen.kt, `dominantColorEnabled` and the Normal/DominantColor background branch): Normal mode tints with the dominant colour again (sx e9f498999).
- tracking:rating-prefs (TrackingRatings.kt, TrackingSettingsPage.kt, tracking/ForkRatingPrefs.kt, ForkRatingPrefsStorage android/ios): in-app rating switch and per-tracker switches; same `nuvio_user_ratings` / `user_ratings_*` keys as 4.3.1. Off hides the rating UI and stops writes; a tracker switched off is skipped.
- sync:profile-clear / sync:profile-delete (ForkSyncHooks.kt): profile switch clears MetaDetailsRepository, SmartDownloadsManager and BatchDownloadCoordinator; deleting a profile removes its subtitle style.
- ui:glass (DetailActionButtons.kt, LibraryScreen.kt, ForkStreamsHooks.glass*): glass look on the details action buttons and the Library header background.

## Torrents (4.4.1, part/tor441)
- features/fork/ForkTorrentHooks.kt: public tracker list (+ngosang/trackerslist best, credit in file), private-torrent detection (passkey announce URLs), the seeds/peers row feeder and the queued flag of torrent downloads.
- fork:torrent:trackers: P2pMetadata.magnetForRequest (Android), TorrentDownloadEngine.ios.kt retain, P2pStreamingEngine.ios.kt startStream/openDownloadStream (iOS playback now uses the same list as Android). Private torrents get only the addon's trackers.
- fork:torrent:private-caches: addMagnetRacingCache(allowCaches) + its two callers; a private torrent never asks public .torrent caches.
- fork:torrent:peers: TorrentDownloadEngine.withStream (Android) and IosTorrentDownloadEngine.withStream feed DownloadTorrentStatsStore through ForkTorrentHooks.withStatsFeed/withSlot; iOS DownloadEngineHandle.streamStats reads nuvio_engine_get_stream_stats.
- library:cloud-folder (MainAppContent.kt openLibraryItem, ForkLibraryHooks.openCloudFolder, rclone/RcloneLibraryFolders.kt, RcloneDiscover.openFolder, SearchRepository.showCloudCatalog): a cloud folder saved in the Library opens Discover > Cloud at that folder instead of a title page.
- cloud:siblings (rclone/RcloneDiscoverGrid.kt file tap, RcloneSiblings.kt, RclonePlaylistRef.Folder.flat in RcloneBrowse.kt / RclonePlaylist.kt): a video opened from a folder listing opens as its folder playlist (natural number order), so auto-next plays the next sibling.
- thumbs:download / thumbs:cloud (downloads/DownloadArtwork.kt, DownloadRows.kt, home/components/PosterGrid.kt, ForkThumbHooks.kt, thumbs/): a frame of the video (320 px, disk cache, 2 at a time, off the main thread) shows under/instead of missing artwork; Android MediaMetadataRetriever, iOS AVAssetImageGenerator then the player's FFmpeg generator.
- downloads:artwork (DownloadsRepository.kt backfillArtwork / setArtwork and the poster fallback in enqueueFromStream, downloads/DownloadArtworkBackfill.kt): a download queued without artwork gets poster, background and episode image from its title's details afterwards.
## 4.4.1 browser and download UX (part/brx441)
- downloads:banner is gone (ForkDownloadBanner*, MainAppContent host, strings). downloads:single-flight: DownloadsRepository.enqueueFromStream / enqueueFromUrl check for a running download of the same stream (videoId + ForkStreamKeys) or the same resolved link (ForkDownloadGate) inside one lock; StreamsScreen.startStreamDownload is wrapped by ForkDownloadHooks.singleFlight.
- streams:download-badge (ForkNscHooks.rememberDownloadBadge): the badge is live ("Downloading 42% · 3.2 MB/s", Downloaded, Failed), repainted at most once a second (ForkDownloadLive, fed by DownloadSpeedStore).
- streams:language-sheet (StreamsScreen.kt, StreamsTabletLayout.kt, SmartStreamControls.kt `languageFilter`, `ChipSection` now internal): audio-language chips moved into the filter sheet as "Audio language"; the chip row shows only when smart sorting (and so the sheet) is off.
- streams:probe-tags (StreamCard.kt root wrapped in a Box; ForkStreamProbeHooks.Tags): "Page" tag and the HTTP status of a direct link in the card's top-right corner. Visible rows only, 2 at a time, 10 min cache, Range bytes=0-2047, never a resolve/playback endpoint; nothing is hidden.
- browser:* (browser/ and webresolver/ are fork-only files): centre dialog (BrowserMirrorUi), single-flight and busy state (BrowserMirrorController), popup rule popupAction (both web views), cosmetic script (ForkBrowserScripts), second bundled host list hosts-adservers.txt (EasyList + AdGuard Mobile, GPL v3; credit in README and LicensesAttributionsPage `fork:browser:adblock-credit`).
- player:media-info (issue 450; ForkMediaInfo*.kt, androidMain ForkMediaInfoExo.kt, strings_fork_player.xml): circled "i" at the end of the player's badge row opens a media info sheet. Upstream touches, one line each: PlayerEngine.kt (`forkMediaInfoRaw` default), PlayerEngine.android.kt (Exo and libmpv overrides), PlayerEngine.ios.kt (mpv override), PlayerTimeline.kt and FoldControls.kt (`ForkPlayerHooks.BadgeRow` replaces the `if (badges.isNotEmpty()) PlayerBadges(...)` block), PlayerScreenRuntimeUi.kt (`ForkPlayerHooks.MediaInfoSheet`), PlaybackInfoModal.kt (`SectionHeader` and `InfoRow` from private to internal). Values are read when the sheet opens and once a second while open; unknown fields are hidden. Tests: ForkMediaInfoTest (host), sim.pinfo.PinfoSimTest (ffmpeg samples against ffprobe, ci-sim.sh).
## 4.4.1 downloader (part/dl441)
- dl:segments (DownloadSegmentPlan.kt moved from androidMain/DownloadSegments.kt: 8 connections per file by default, 16 at most, no part under 20 MB; AndroidDownloadTransfer.kt: probe for a link with no Content-Length, per-host lease; iOS: DownloadsPlatformDownloader.ios.kt startLegacyDownload -> ForkIosSegments.tryRun / discardInterruptedRun).
- dl:zip-gate (AndroidDownloadScheduler.kt zipFitsOnDisk; IosArchiveDownload.kt): a zip of one video downloads whole and is unpacked afterwards when the archive and the video fit; otherwise it is unpacked while it downloads (ForkDownloadHooks.zipNeedsStreaming).
- dl:partial-remote (PartialPlayback.kt GrowingLocalFile.coverage/openRemote, PartialFileLocation.coverage/remoteFill; GrowingFileServer.kt; GrowingFileDataSource.android.kt; both partialFileLocation): play while downloading serves finished ranges from disk and fetches the missing ones from the source.
## 4.5.0 final-review fixes (part/fix450)
- streams:probe-tags now sits in the name row (StreamCard.kt trailing slot of StreamNameWithInstantService; the Box wrapper is gone, the Row is upstream's again). The tag row also carries the live download text, so streams:download-badge no longer feeds LocalStreamHighlight: StreamDestination.kt provides `LocalForkDownloadBadge` (a stable holder) and each row derives its own text (ForkStreamProbeHooks.Tags), so a tick recomposes only changed rows.
- streams:audio-reset (SmartStreamControls.kt Reset calls ForkStreamAudioFilter.reset()).
- downloads:resume-paused (DownloadsRepository.enqueueFromStream / enqueueFromUrl resume a paused download of the same stream or link); enqueue and every non-progress state change are written before returning (persist(writeThrough)).
- browser:adblock-lists (WebResolverWebView.ios.kt installAdBlockRules -> ForkIosAdRules.kt; AdBlockList.core / parseLayered): one compile per list hash per session, failures remembered, AdAway list as the fallback, rule limit enforced, older compiled lists removed.
- browser:cosmetic (ForkBrowserPolicy.kt): tapped target=_blank links open in the page view; challenge frames and form boxes are never hidden.
## 4.5.0 download poster (part/poster450, issue 450 item 21)
- browser:title-context (ForkWebTitle.kt fork-only: WebTitleContext, one-shot ForkWebTitle, BrowserDownloadArtwork): StreamDestination.kt and PlayerDestination.kt offer the title right before `openExternalStreamUrl`; MainAppContent.kt takes it in `openExternalStreamUrl` and passes it to `WebResolverHost.findDirectLink(url, title)`; WebResolverHost / BrowserOverlayState / BrowserScreen / BrowserMirrorController carry it (`titleContext`, MirrorActions.downloadTitled / openBrowserTitled) to the download.
- downloads:url-artwork (DownloadsRepository.enqueueFromUrl / buildUrlDownloadItem take an optional UrlDownloadArtwork, UrlDownloadArtwork.kt): the record is queued with the title's poster, background and logo; its browser id is unchanged. A record still without a poster gets one after queuing: from the title's details when the context has an id, else from the file name (RcloneNameParser title and year, RcloneArt.lookup; `remote = ""` skips the index note in RcloneArt.noteIndex).
- ci:browser-sim (sim.yml job `browser`): scripts/browser-sim/cosmetic-check.py in real Chromium (Playwright).
## 4.5.0 resume with a changed link and host refusals (part/resume450, issue 450 items 22 and 23)
- resume:verify / resume:keep-ranges (ForkResume.kt fork-only; AndroidDownloadTransfer.kt start of transferAndroidDownload, DownloadSegments.kt downloadSegments + SegmentState.finishedRanges, AndroidDownloadStore.begin, DownloadsPlatformDownloader.ios.kt legacy start): a partial file adopted for a new link is checked (length, ETag/Last-Modified, 64 KB samples at finished offsets) before anything is cut; another file keeps the partial and stops with `DOWNLOAD_OTHER_FILE`; an expired link (401/403/404/410) keeps every finished range.
- resume:attach / resume:web-retry (DownloadsRepository.enqueueFromUrl, retryWithSource, attachSource): the same file under a new link continues the unfinished download in place.
- resume:failure / resume:refresh (DownloadsRepository.beginDownload onFailure, refreshLink, ForkResumeHooks.kt, AndroidDownloadScheduler.fail, iOS failure sites): an expired link looks the stream up again once per failure; DownloadActionSheet "Refresh link" row.
- resume:other-file (DownloadStatusTexts.kt, DownloadRows.kt, DownloadActionSheet.kt, DownloadsScreen.kt, strings_fork_resume.xml): status text, "Start over" row with a confirm.
- hosts:* (ForkHostLimits.kt fork-only, SessionCookies.kt, AndroidDownloadTransfer.kt, DownloadSegments.kt ConnectionGate, ForkIosSegments.kt, HttpRangeSource.kt, AndroidArchiveDownload.kt): one browser User-Agent on every request, session cookies on every hop, a refused (401/403/429/503) request waits and asks the original link again, an adaptive per-host connection share (halved on refusal, raised by a clean file).

## 4.5.x Add link and poster from the file name (part/addurl450, issue 450 items 25, 26)
- downloads:add-link (fork-only: downloads/ForkAddLink.kt probe, ForkAddLinkSheet.kt sheet + share chooser, values/strings_fork_addurl.xml): DownloadsScreen gets a Link icon in the header (root page only, clipboard link prefills the sheet) and the sheet; the probe reuses the browser's MirrorProbeHttp (one ranged GET, name from Content-Disposition or the URL, size from Content-Range/Content-Length; `totalSize` in MirrorProbe.kt made internal). Download calls `BrowserDownloadArtwork.start`, which calls the existing `DownloadsRepository.enqueueFromUrl` (no change to the request engine). A page answer offers the in-app browser instead.
- Share target: the manifest already routes Share > text/plain to LinkActivity; it now sends `nuvio://sharelink?url=` (AppUrlBridge `AppDeepLink.ShareLink`), MainAppContent shows `ForkShareLinkChooser` (Open in browser / Download); Download goes to Downloads with the sheet on that link. iOS has no share extension: paste only (same sheet).
- downloads:name-artwork (fork-only: downloads/ForkNameArtwork.kt): poster from the file name through the cloud index's parser and lookup (`RcloneNameParser`, `RcloneArt.lookup`, `RcloneMatcher` threshold), only for names that carry a year, an episode or release tags. `BrowserDownloadArtwork.nameLookup` defaults to it; `DownloadsRepository.backfillArtwork` also calls `ForkNameArtwork.schedule` (one lookup at a time, 400 ms apart, each record once per launch; lookups and misses are cached by RcloneArt) for link and cloud records that have no artwork.

## 4.5.1 stream probe (part/edge-probe)
- streams:probe-tags: the probe now sends the playback request (the link's proxyHeaders through sanitizePlaybackHeaders, a browser User-Agent when it has none, the player's NuvioPlayer/1.0 fallback agent after a 401/403/429, then the first request again after the downloader's first refusal backoff). Tag only when every ask is refused (401/403) or for 404/410 and other plain 4xx; 429, 408, 416, 425 and 5xx give no tag. The chips sit in the card's top-right corner again (StreamCard.kt root in a Box, `ForkStreamProbeHooks.CornerTags`), as plain words (Blocked / Gone / Can't play) with the code; the name row keeps only the download text (`Tags`).
- streams:play-check (4.5.2, replaces probe-warn and the list-wide probe): no link is probed when a list loads. Every play tap (StreamsScreen `selectStream`, PlayerStreamList) goes through `StreamPlayGate` (ForkPlayGate.kt): the centered DialogSurface with a loader shows while ONE check of the link runs (the item 33 request and retries, 8 s, no answer = play). OK plays at once; Blocked/Gone shows a soft warning in the same dialog and plays after 3 s unless Cancel; a second tap meanwhile is ignored. Verdicts are kept for the session (`StreamProbeScheduler`); a chip shows only on failed links, in the badge row (`ForkStreamProbeHooks.BadgeChips`), never over the name row. No top toast.

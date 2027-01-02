package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.DirectDebridStreamPreparer
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.toLocalStream
import com.nuvio.app.features.downloads.DownloadSubtitles
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.downloads.ForkOwnSource
import com.nuvio.app.features.rclone.RclonePlaylist
import com.nuvio.app.features.rclone.RclonePlaylistRefs
import com.nuvio.app.features.rclone.RcloneStreamQuery
import com.nuvio.app.features.rclone.RcloneStreamSource
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object StreamsRepository {
    private val log = Logger.withTag("StreamsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(StreamsUiState())
    val uiState: StateFlow<StreamsUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeRequestKey: String? = null
    private var deferredBadges: DeferredStreamBadges? = null
    // Set when cancelLoading cut a search short; the next load of the same request must not auto-play again. // fork:streams:resume-after-cancel
    private var interruptedRequestKey: String? = null

    /** The slot of the page on screen, so its own-download rows can follow the downloads while it is open. // fork:follow452 */
    private class LiveSlot(val token: String, val type: String, val videoId: String, val parentMetaId: String?, val season: Int?, val episode: Int?)
    @kotlin.concurrent.Volatile
    private var liveSlot: LiveSlot? = null

    init {
        // fork:follow452: the downloaded group (progress, finished, deleted) is rebuilt as the downloads change.
        scope.launch {
            DownloadsRepository.uiState.map { it.items }.distinctUntilChanged().conflate().collect {
                val slot = liveSlot ?: return@collect
                val group = try {
                    findDownloadedStreamGroup(slot.type, slot.videoId, slot.parentMetaId, slot.season, slot.episode)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@collect
                }
                _uiState.update { current -> if (liveSlot === slot) current.withDownloadedGroup(slot.token, group) else current }
            }
        }
        // A release that just failed for good, or played, is relabelled and moved in the list on screen.
        scope.launch {
            UsenetPlayback.outcomeChanges.drop(1).collect {
                _uiState.update { current ->
                    val groups = UsenetPlayback.arrangeOutcomes(current.groups)
                    if (groups === current.groups) current else current.copy(groups = groups)
                }
            }
        }
    }

    fun requestToken(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        manualSelection: Boolean = false,
    ): String =
        "$type::$videoId::$season::$episode::$manualSelection"

    fun load(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = false,
        )
    }

    fun reload(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = true,
        )
    }

    private fun load(type: String, videoId: String, parentMetaId: String?, season: Int?, episode: Int?, manualSelection: Boolean, forceRefresh: Boolean) {
        val pluginUiState = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        }
        val requestToken = requestToken(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
        )
        val requestKey = "$requestToken::pluginsGrouped=${pluginUiState.groupStreamsByRepository}"
        val currentState = _uiState.value
        if (
            !forceRefresh &&
            activeRequestKey == requestKey &&
            (currentState.groups.isNotEmpty() || currentState.emptyStateReason != null || currentState.isAnyLoading)
        ) {
            log.d { "Skipping stream reload for unchanged request type=$type id=$videoId" }
            // Playback paused the badges of the streams shown; back on the list, they carry on.
            deferredBadges?.resume()
            return
        }

        val resumedAfterCancel = interruptedRequestKey == requestKey // fork:streams:resume-after-cancel
        interruptedRequestKey = null
        activeRequestKey = requestKey
        activeJob?.cancel()
        deferredBadges?.cancel()
        deferredBadges = null
        _uiState.value = StreamsUiState(requestToken = requestToken)

        PlayerSettingsRepository.ensureLoaded()
        val playerSettings = PlayerSettingsRepository.uiState.value
        val debridSettings = DebridSettingsRepository.snapshot()
        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        InAppLogger.info( // fork:streams:smart-autoplay
            "Streams/StreamsRepository",
            "Loading streams type=$type id=$videoId season=${season ?: -1} episode=${episode ?: -1} " +
                "manual=$manualSelection force=$forceRefresh",
        )
        val autoPlayMode = playerSettings.streamAutoPlayMode
        val smartSettings = SmartStreamSettingsRepository.state.value // fork:streams:smart-autoplay
        val smartAutoPlay = !manualSelection && !resumedAfterCancel && smartSettings.autoPlay
        val smartDevice = if (smartAutoPlay) currentSmartDeviceProfile() else null
        val isAutoPlayEnabled = smartAutoPlay || (
            !manualSelection && !resumedAfterCancel && autoPlayMode != StreamAutoPlayMode.MANUAL &&
                !(autoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                    !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex))
            )

        // Look up persisted binge group when both settings are enabled
        val persistedBingeGroup = if (
            playerSettings.streamAutoPlayPreferBingeGroup &&
            playerSettings.streamAutoPlayReuseBingeGroup
        ) {
            parentMetaId?.let { BingeGroupCacheRepository.get(it) }
        } else null
        val persistedFilename = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getFilename(it) }
        } else null
        val persistedInfoHash = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getInfoHash(it) }
        } else null

        // Enable direct auto-play flow if normal auto-play is enabled,
        // OR if we have a persisted binge group in MANUAL mode
        val bingeGroupDirectFlow = !manualSelection && !resumedAfterCancel && // fork:streams:smart-autoplay
            persistedBingeGroup != null &&
            autoPlayMode == StreamAutoPlayMode.MANUAL
        val isDirectAutoPlayFlow = isAutoPlayEnabled || bingeGroupDirectFlow

        if (isDirectAutoPlayFlow) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isDirectAutoPlayFlow = true,
                autoPlayDecided = true,
                showDirectAutoPlayOverlay = true,
            )
        }

        val downloadedGroup = findDownloadedStreamGroup(type, videoId, parentMetaId, season, episode) // fork:streams:downloaded-rclone-groups
        liveSlot = LiveSlot(requestToken, type, videoId, parentMetaId, season, episode) // fork:follow452
        val rcloneResult = launchRcloneGroup(type, videoId, parentMetaId, season, episode, requestToken)

        if (RcloneItemRef.isRcloneId(parentMetaId ?: videoId)) {
            // A cloud file has no addon to ask: the one group comes from the index (launchRcloneGroup above).
            _uiState.update { it.copy(isAnyLoading = it.groups.isEmpty(), autoPlayDecided = true) }
            activeJob = scope.launch {
                val group = withTimeoutOrNull(RCLONE_FILE_WAIT_MS) { rcloneResult.await() }
                _uiState.update { current ->
                    when {
                        current.requestToken != requestToken -> current
                        group == null -> current.copy(
                            isAnyLoading = false,
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            emptyStateReason = StreamsEmptyStateReason.NoStreamsFound,
                        )
                        else -> current.copy(
                            isAnyLoading = false,
                            autoPlayStream = if (isDirectAutoPlayFlow) group.streams.firstOrNull() else current.autoPlayStream,
                            autoPlayCandidates = if (isDirectAutoPlayFlow) group.streams else current.autoPlayCandidates,
                            emptyStateReason = null,
                        )
                    }
                }
            }
            return
        }

        val embeddedStreams = MetaDetailsRepository.findEmbeddedStreams(videoId)
        if (embeddedStreams.isNotEmpty()) {
            log.d { "Using ${embeddedStreams.size} embedded streams for type=$type id=$videoId" }
            InAppLogger.info("Streams/StreamsRepository", "Using embedded streams count=${embeddedStreams.size} type=$type id=$videoId") // fork:streams:downloaded-rclone-groups
            val group = AddonStreamGroup(
                addonName = embeddedStreams.first().addonName,
                addonId = "embedded",
                streams = embeddedStreams,
                isLoading = false,
            )
            val presentedGroup = StreamBadgePresentation.apply(
                groups = listOf(group),
                rules = streamBadgeRules,
            ).firstOrNull() ?: group
            val finalGroups = listOfNotNull(downloadedGroup, presentedGroup) // fork:streams:downloaded-rclone-groups
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                groups = finalGroups, // fork:streams:downloaded-rclone-groups
                autoPlayDecided = true,
                activeAddonIds = finalGroups.map { it.addonId }.toSet(), // fork:streams:downloaded-rclone-groups
                isAnyLoading = false,
            )
            return
        }

        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh, debridSettings)
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        val pluginScrapers = if (AppFeaturePolicy.pluginsEnabled && !isNativeServerRequest) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val pluginProviderGroups = pluginScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )
        // Built-in sources are searched on play, so a title can play even with no addon installed.
        val usenetSource = if (isNativeServerRequest) null else UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)

        fun showOnlyDownloadedOrEmpty(reason: StreamsEmptyStateReason, logMessage: String) { // fork:streams:downloaded-only-empty
            _uiState.value = if (downloadedGroup != null) {
                StreamsUiState(
                    requestToken = requestToken,
                    groups = listOf(downloadedGroup),
                    activeAddonIds = setOf(DOWNLOADED_ADDON_ID),
                    isAnyLoading = false,
                    autoPlayDecided = true,
                )
            } else {
                InAppLogger.warn("Streams/StreamsRepository", logMessage)
                StreamsUiState(
                    requestToken = requestToken,
                    isAnyLoading = false,
                    emptyStateReason = reason,
                    autoPlayDecided = true,
                )
            }
        }

        if (installedAddons.isEmpty() && pluginProviderGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            showOnlyDownloadedOrEmpty( // fork:streams:downloaded-only-empty
                StreamsEmptyStateReason.NoAddonsInstalled,
                "No stream addons or plugin scrapers installed for type=$type id=$videoId",
            )
            return
        }

        val streamAddons = installedAddons
            .mapNotNull { addon ->
                val manifest = addon.manifest ?: return@mapNotNull null
                if (!manifest.supportsStream(type, videoId)) return@mapNotNull null

                InstalledStreamAddonTarget(
                    addonName = addon.displayTitle.ifBlank { manifest.name },
                    addonId = addon.streamAddonInstanceId(manifest.id),
                    manifest = manifest,
                    manifestUrl = addon.manifestUrl,
                )
            }

        val animeMatcher = AnimePreferredAddonRepository.matcherFor(type, videoId, parentMetaId) // fork:streams:anime-matcher
        if (animeMatcher != null) {
            val stored = AnimePreferredAddonRepository.stored.value
            streamAddons.filter { animeAddonMatches(stored, it.addonId, it.addonName) }
                .forEach { preferredGroupIds += it.addonId }
        }
        log.d { "Found ${streamAddons.size} addons for stream type=$type id=$videoId" }
        InAppLogger.info( // fork:streams:anime-matcher
            "Streams/StreamsRepository",
            "Found addons=${streamAddons.size} pluginGroups=${pluginProviderGroups.size} pluginScrapers=${pluginScrapers.size} " +
                "for type=$type id=$videoId",
        )

        if (streamAddons.isEmpty() && pluginProviderGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            showOnlyDownloadedOrEmpty( // fork:streams:anime-matcher
                StreamsEmptyStateReason.NoCompatibleAddons,
                "No compatible stream addon/plugin for type=$type id=$videoId",
            )
            return
        }

        // Initialise loading placeholders
        val searchTargets = StreamSearchTargets(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            streamAddons = streamAddons,
            serverSources = serverSources,
            pluginProviderGroups = pluginProviderGroups,
            usenetSource = usenetSource,
        )
        val installedAddonOrder = BuiltInUsenetOrder.sourceOrder(
            addonNames = streamAddons.map { it.addonName },
            addonUrls = streamAddons.map { it.manifestUrl },
            usenetName = usenetSource?.addonName,
            addonsAbove = UsenetRepository.sources().addonsAbove,
        )
        val placeholderGroups = StreamAutoPlaySelector.orderAddonStreams(streamAddons.map { addon -> // fork:streams:downloaded-rclone-groups
            AddonStreamGroup(
                addonName = addon.addonName,
                addonId = addon.addonId,
                streams = emptyList(),
                isLoading = true,
            )
        } + pluginProviderGroups.map { providerGroup ->
            AddonStreamGroup(
                addonName = providerGroup.addonName,
                addonId = providerGroup.addonId,
                streams = emptyList(),
                isLoading = true,
            )
        } + serverSources.map { it.loadingGroup() } + listOfNotNull(usenetSource?.loadingGroup()),
            installedAddonOrder, preferredGroupIds)
        val initialGroups = listOfNotNull(downloadedGroup) + placeholderGroups // fork:streams:downloaded-rclone-groups
        val isInitiallyLoading = initialGroups.any { it.isLoading }
        _uiState.value = StreamsUiState(
            requestToken = requestToken,
            groups = initialGroups,
            activeAddonIds = initialGroups.map { it.addonId }.toSet(),
            isAnyLoading = isInitiallyLoading,
            emptyStateReason = null,
            isDirectAutoPlayFlow = isDirectAutoPlayFlow,
            autoPlayDecided = true,
            showDirectAutoPlayOverlay = isDirectAutoPlayFlow,
        )

        val badges = DeferredStreamBadges(scope, streamBadgeRules) { matched ->
            _uiState.update { current ->
                val groups = StreamBadgePresentation.merge(current.groups, matched)
                if (groups === current.groups) current else current.copy(groups = groups)
            }
        }
        deferredBadges = badges

        activeJob = scope.launch {
            val pluginRemainingByAddonId = pluginProviderGroups
                .associate { it.addonId to it.scrapers.size }
                .toMutableMap()
            val pluginFirstErrorByAddonId = mutableMapOf<String, String>()
                pluginProviderGroups.sumOf { it.scrapers.size } +
                serverSources.size

            val installedAddonNames = installedAddonOrder.toSet()
            val installedAddonIds = streamAddons.map { it.addonId }.toSet()
            val autoPlayAddonIds = installedAddonIds + listOfNotNull(usenetSource?.addonId)
            var autoSelectTriggered = false
            var timeoutElapsed = false
            fun smartRanking(): SmartAutoPlayRanking? = smartDevice?.let { device -> // fork:streams:smart-autoplay
                SmartStreamRanking.rankForAutoPlay(
                    streams = _uiState.value.inSeasonStreams,
                    settings = smartSettings,
                    device = device,
                    debridEnabled = debridSettings.canResolvePlayableLinks,
                    isEpisode = season != null && episode != null,
                    preferredBingeGroup = persistedBingeGroup,
                )
            }

            fun smartEvaluation(ranking: SmartAutoPlayRanking): StreamAutoPlayEvaluation {
                val ready = ranking.ranked.map { it.stream }
                return StreamAutoPlayEvaluation(stream = ready.firstOrNull(), readyStreams = ready)
            }

            fun evaluateAutoPlay(bingeGroupOnly: Boolean = false): StreamAutoPlayEvaluation =
                if (smartAutoPlay && !bingeGroupOnly) { // fork:streams:smart-autoplay
                    smartRanking()?.let(::smartEvaluation) ?: StreamAutoPlayEvaluation()
                } else StreamAutoPlaySelector.evaluateAutoPlayStream(
                    streams = _uiState.value.inSeasonStreams.preferringAddon(animeMatcher),
                    mode = autoPlayMode,
                    regexPattern = playerSettings.streamAutoPlayRegex,
                    source = playerSettings.streamAutoPlaySource,
                    installedAddonNames = installedAddonNames,
                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                    selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                    preferredBingeGroup = persistedBingeGroup,
                    preferBingeGroupInSelection = persistedBingeGroup != null,
                    bingeGroupOnly = bingeGroupOnly,
                    debridEnabled = debridSettings.canResolvePlayableLinks,
                    activeResolverProviderId = debridSettings.activeResolverProviderId,
                )

            fun settleAutoPlay(evaluation: StreamAutoPlayEvaluation) {
                if (autoSelectTriggered) return
                autoSelectTriggered = true
                _uiState.update { current ->
                    if (current.requestToken != requestToken) return@update current // fork:streams:season-scope
                    if (evaluation.stream == null) {
                        current.copy(
                            autoPlayStream = null,
                            autoPlayCandidates = emptyList(),
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                        )
                    } else {
                        current.copy(
                            autoPlayStream = evaluation.stream,
                            autoPlayCandidates = evaluation.readyStreams,
                        )
                    }
                }
            }

            fun updateAutoPlayAfterStreamsChanged() {
                if (!isDirectAutoPlayFlow || autoSelectTriggered) return
                if (_uiState.value.requestToken != requestToken) return // fork:streams:season-scope

                // Try binge group + filename first (most precise), then infoHash
                if (persistedBingeGroup != null && !timeoutElapsed) {
                    val allStreams = _uiState.value.inSeasonStreams // fork:streams:season-scope
                    // Filename match
                    if (persistedFilename != null) {
                        val nextFilename = run {
                            val extracted = FilenameEpisodeMatcher.extractSeasonEpisode(persistedFilename)
                            if (extracted != null) {
                                FilenameEpisodeMatcher.buildNextFilename(
                                    persistedFilename, extracted.first, extracted.second, season, episode ?: 0
                                ) ?: persistedFilename
                            } else persistedFilename
                        }
                        val bingeAndFilename = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                FilenameEpisodeMatcher.matches(stream.behaviorHints.filename, nextFilename)
                        }
                        if (bingeAndFilename != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndFilename, allStreams))
                            return
                        }
                    }
                    // InfoHash match (fallback when filename didn't match or was null)
                    if (persistedInfoHash != null) {
                        val bingeAndInfoHash = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                stream.infoHash?.equals(persistedInfoHash, ignoreCase = true) == true
                        }
                        if (bingeAndInfoHash != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndInfoHash, allStreams))
                            return
                        }
                    }
                }

                if (smartAutoPlay) { // fork:streams:smart-autoplay
                    val ranking = smartRanking() ?: return
                    val groups = _uiState.value.groups.filterNot { it.isLocalDownload }
                    _uiState.update { current ->
                        current.copy(
                            smartAutoPlaySearch = SmartAutoPlaySearch(
                                loadedSources = groups.count { !it.isLoading },
                                totalSources = groups.size,
                                candidateSummary = ranking.ranked.firstOrNull()?.info?.summary(instantLabel = null),
                            ),
                        )
                    }
                    val allLoaded = groups.none { it.isLoading }
                    when {
                        allLoaded -> settleAutoPlay(smartEvaluation(ranking))
                        timeoutElapsed && ranking.ranked.isNotEmpty() -> settleAutoPlay(smartEvaluation(ranking))
                    }
                    return
                }

                val earlyEvaluation = when {
                    timeoutElapsed -> evaluateAutoPlay()
                    persistedBingeGroup != null -> evaluateAutoPlay(bingeGroupOnly = true)
                    else -> null
                }
                if (earlyEvaluation?.stream != null) {
                    settleAutoPlay(earlyEvaluation)
                    return
                }

                if (
                    _uiState.value.groups.areAutoPlaySourcesLoaded(
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonIds = autoPlayAddonIds,
                    )
                ) {
                    settleAutoPlay(evaluateAutoPlay())
                }
            }

            fun presentStreamGroup(group: AddonStreamGroup): AddonStreamGroup {
                // Results held from earlier predate releases tried since: label and arrange them again.
                val arrangedGroup = UsenetPlayback.arrangeOutcomes(group)
                val badgeGroup = badges.present(arrangedGroup) { stream ->
                    DebridStreamPresentation.rendersBadges(stream, debridSettings)
                }
                val presented = DebridStreamPresentation.apply( // fork:streams:season-scope
                    groups = listOf(badgeGroup),
                    settings = debridSettings,
                ).firstOrNull() ?: badgeGroup
                return StreamSeason.mark(presented, season) // fork:streams:season-scope
            }

            fun publishAddonGroup(group: AddonStreamGroup) {
                _uiState.update { current ->
                    if (current.requestToken != requestToken) return@update current // fork:streams:season-scope
                    val updated = StreamAutoPlaySelector.orderAddonStreams(
                        groups = current.groups.map { currentGroup ->
                            if (currentGroup.addonId == group.addonId) group else currentGroup
                        },
                        installedOrder = installedAddonOrder,
                        preferredGroupIds = preferredGroupIds,
                    )
                    val anyLoading = updated.any { it.isLoading }
                    current.copy(
                        groups = updated,
                        isAnyLoading = anyLoading,
                        emptyStateReason = updated.toEmptyStateReason(anyLoading),
                    )
                }
                updateAutoPlayAfterStreamsChanged()
            }

            // A file of the user's own beats the addons: auto-play gives the local index a short head start and, when it // fork:streams:rclone-head-start
            // has a match, plays it without waiting for any addon. A slow or empty index only costs the wait.
            // No selected cloud remote: nothing to wait for, and the index is never opened.
            if (isDirectAutoPlayFlow && com.nuvio.app.features.rclone.RcloneLibrary.activeRemotes.value.isNotEmpty()) {
                val rcloneGroup = withTimeoutOrNull(RCLONE_AUTOPLAY_WAIT_MS) { rcloneResult.await() }
                val localStream = rcloneGroup?.streams?.firstOrNull()
                if (localStream != null && _uiState.value.requestToken == requestToken) {
                    settleAutoPlay(StreamAutoPlayEvaluation(stream = localStream, readyStreams = rcloneGroup.streams))
                }
            }

            retryContext = StreamRetryContext(
                token = requestToken,
                targets = searchTargets,
                present = ::presentStreamGroup,
                publish = ::publishAddonGroup,
            )

            updateAutoPlayAfterStreamsChanged()

            val timeoutJob = if (smartAutoPlay) { // fork:streams:smart-autoplay
                val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds
                val maxWaitMs = when {
                    timeoutSeconds <= 0 -> 0L
                    timeoutSeconds == Int.MAX_VALUE -> SMART_AUTOPLAY_UNLIMITED_WAIT_MS
                    else -> timeoutSeconds * 1_000L
                }
                launch {
                    delay(maxWaitMs)
                    timeoutElapsed = true
                    updateAutoPlayAfterStreamsChanged()
                }
            } else if (isDirectAutoPlayFlow) {
                val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds
                val isUnlimitedTimeout = timeoutSeconds == Int.MAX_VALUE
                // Timeout semantics:
                // - 0 (instant): timeoutElapsed immediately, full select on each response
                // - 1-30 (bounded): wait the configured delay, then full select
                // - unlimited (Int.MAX_VALUE): timeoutElapsed immediately, full select on each response,
                //   with 60s hard fallback to stream picker
                if (timeoutSeconds <= 0 || isUnlimitedTimeout) {
                    timeoutElapsed = true
                    // For unlimited: launch a hard 60s fallback to dismiss overlay
                    if (isUnlimitedTimeout) {
                        launch {
                            delay(60_000L)
                            if (!autoSelectTriggered) {
                                settleAutoPlay(evaluateAutoPlay())
                            }
                        }
                    } else {
                        null
                    }
                } else {
                    // Bounded timeout (1-30s)
                    launch {
                        delay(timeoutSeconds * 1_000L)
                        timeoutElapsed = true
                        if (!autoSelectTriggered) {
                            val allStreams = _uiState.value.inSeasonStreams // fork:streams:season-scope
                            if (allStreams.isNotEmpty()) {
                                val evaluation = evaluateAutoPlay()
                                if (evaluation.stream != null || !evaluation.hasPendingDebridCandidate) {
                                    settleAutoPlay(evaluation)
                                }
                            }
                        }
                    }
                }
            } else {
                null
            }

            StreamSearchSessions.search(
                profileId = ProfileRepository.activeProfileId,
                targets = searchTargets,
                forceRefresh = forceRefresh,
            ).collect { completion ->
                when (completion) {
                    is StreamLoadCompletion.Addon -> {
                        val result = completion.group
                        publishAddonGroup(presentStreamGroup(result))
                    }

                    is StreamLoadCompletion.PluginScraper -> {
                        val remaining = (pluginRemainingByAddonId[completion.addonId] ?: 1) - 1
                        pluginRemainingByAddonId[completion.addonId] = remaining.coerceAtLeast(0)
                        if (!completion.error.isNullOrBlank() && pluginFirstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                            pluginFirstErrorByAddonId[completion.addonId] = completion.error
                        }

                        _uiState.update { current ->
                            if (current.requestToken != requestToken) return@update current // fork:streams:season-scope
                            val updated = StreamAutoPlaySelector.orderAddonStreams(
                                groups = current.groups.map { group ->
                                    if (group.addonId != completion.addonId) {
                                        group
                                    } else {
                                        val mergedStreams = if (completion.streams.isEmpty()) {
                                            group.streams
                                        } else {
                                            (group.streams + StreamBadgePresentation.applyToStreams(completion.streams, streamBadgeRules).map { StreamSeason.mark(it, season) }) // fork:streams:season-scope
                                                .sortedForGroupedDisplay()
                                        }
                                        val stillLoading = remaining > 0
                                        val finalError = if (mergedStreams.isEmpty() && !stillLoading) {
                                            pluginFirstErrorByAddonId[completion.addonId]
                                        } else {
                                            null
                                        }
                                        group.copy(
                                            streams = mergedStreams,
                                            isLoading = stillLoading,
                                            error = finalError,
                                        )
                                    }
                                },
                                installedOrder = installedAddonOrder,
                                preferredGroupIds = preferredGroupIds,
                            )
                            val anyLoading = updated.any { it.isLoading }
                            current.copy(
                                groups = updated,
                                isAnyLoading = anyLoading,
                                emptyStateReason = updated.toEmptyStateReason(anyLoading),
                            )
                        }
                        updateAutoPlayAfterStreamsChanged()
                    }

                }
            }

            // A search dropped before it finished leaves its remaining sources without a result.
            _uiState.update { if (it.requestToken != requestToken) it else it.withoutPendingGroups() } // fork:streams:season-scope

            launch {
                DirectDebridStreamPreparer.prepare(
                    streams = _uiState.value.groups
                        .filter { it.addonId in installedAddonIds }
                        .flatMap { it.streams },
                    season = season,
                    episode = episode,
                    playerSettings = playerSettings,
                    installedAddonNames = installedAddonNames,
                ) { original, prepared ->
                    _uiState.update { current ->
                        if (current.requestToken != requestToken) return@update current // fork:streams:season-scope
                        current.copy(
                            groups = DirectDebridStreamPreparer.replacePreparedStream(
                                groups = current.groups,
                                original = original,
                                prepared = prepared,
                                eligibleGroupIds = installedAddonIds,
                            ),
                        )
                    }
                    updateAutoPlayAfterStreamsChanged()
                }
            }

            if (isDirectAutoPlayFlow && !autoSelectTriggered) {
                settleAutoPlay(evaluateAutoPlay())
            }
            InAppLogger.info( // fork:streams:season-scope
                "Streams/StreamsRepository",
                "Finished loading streams type=$type id=$videoId groups=${_uiState.value.groups.size} streams=${_uiState.value.groups.sumOf { it.streams.size }}",
            )
            timeoutJob?.cancel()
        }
    }

    private class StreamRetryContext( // fork:streams:retry
        val token: String,
        val targets: StreamSearchTargets,
        val present: (AddonStreamGroup) -> AddonStreamGroup,
        val publish: (AddonStreamGroup) -> Unit,
    )

    private var retryContext: StreamRetryContext? = null

    /** True when [group] came from an installed stream addon that can be asked again on its own. */
    fun canRetryAddon(group: AddonStreamGroup): Boolean {
        val context = retryContext ?: return false
        return group.needsRetry && context.token == _uiState.value.requestToken &&
            context.targets.streamAddons.any { it.addonId == group.addonId }
    }

    /** Re-queries only [addonId]; every other addon's streams stay as they are. */
    fun retryAddon(addonId: String) {
        val context = retryContext ?: return
        val addon = context.targets.streamAddons.firstOrNull { it.addonId == addonId } ?: return
        if (context.token != _uiState.value.requestToken) return
        val current = _uiState.value.groups.firstOrNull { it.addonId == addonId } ?: return
        if (current.isLoading) return
        context.publish(current.copy(isLoading = true, error = null))
        scope.launch {
            val group = fetchStreamAddonGroup(context.targets, addon, forceRefresh = true)
            if (context.token == _uiState.value.requestToken) context.publish(context.present(group))
        }
    }

    fun toggleOtherSeasons() {
        _uiState.update { it.copy(showOtherSeasons = !it.showOtherSeasons) }
    }

    fun selectFilter(addonId: String?) {
        _uiState.update { it.copy(selectedFilter = addonId) }
    }

    fun consumeAutoPlay() {
        activeRequestKey = null
        _uiState.update {
            it.copy(
                autoPlayStream = null,
                autoPlayCandidates = emptyList(),
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
            )
        }
    }

    fun skipAutoPlayStream(stream: StreamItem): Boolean {
        var hasNext = false
        _uiState.update { current ->
            val failedIndex = current.autoPlayCandidates.indexOf(stream)
            val remaining = if (failedIndex >= 0) {
                current.autoPlayCandidates.drop(failedIndex + 1)
            } else {
                current.autoPlayCandidates.drop(1)
            }
            hasNext = remaining.isNotEmpty()
            current.copy(
                autoPlayStream = remaining.firstOrNull(),
                autoPlayCandidates = remaining,
                isDirectAutoPlayFlow = remaining.isNotEmpty(),
                showDirectAutoPlayOverlay = remaining.isNotEmpty(),
                overlayMessage = null,
            )
        }
        return hasNext
    }

    fun cancelLoading() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        // This hands over to playback: badges wait so they don't slow its start.
        deferredBadges?.pause()
        _uiState.update { current ->
            if (!current.isAnyLoading && current.groups.none { it.isLoading }) {
                current
            } else {
                // Let the next load() of this request re-join the session for the late groups. // fork:streams:resume-after-cancel
                interruptedRequestKey = activeRequestKey
                activeRequestKey = null
                val updatedGroups = current.groups.map { group ->
                    if (group.isLoading) group.copy(isLoading = false) else group
                }
                current.copy(
                    groups = updatedGroups,
                    isAnyLoading = false,
                    emptyStateReason = if (updatedGroups.isEmpty()) {
                        current.emptyStateReason
                    } else {
                        updatedGroups.toEmptyStateReason(anyLoading = false)
                    },
                )
            }
        }
    }

    fun clear() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        deferredBadges?.cancel()
        deferredBadges = null
        activeRequestKey = null
        liveSlot = null // fork:follow452
        interruptedRequestKey = null // fork:streams:resume-after-cancel
        _uiState.value = StreamsUiState()
    }

    fun setOverlayVisible(visible: Boolean, message: String? = null) {
        _uiState.update { it.copy(showDirectAutoPlayOverlay = visible, overlayMessage = message) }
    }

    private var rcloneJob: Job? = null // fork:streams:rclone-source

    /**
     * Adds the user's indexed rclone files to the list once the local index answers, on top like the downloaded copy.
     * Index reads only; it never delays the addons, and a late answer for an older request is dropped.
     */
    private fun launchRcloneGroup(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        requestToken: String,
    ): CompletableDeferred<AddonStreamGroup?> {
        rcloneJob?.cancel()
        val result = CompletableDeferred<AddonStreamGroup?>()
        rcloneJob = scope.launch {
            try {
                val metaId = parentMetaId ?: if (season != null && episode != null) videoId.removeSuffix(":$season:$episode") else videoId
                val file = RcloneItemRef.parse(metaId)
                val group = if (file != null) {
                    if (RclonePlaylistRefs.isPlaylist(file) && season != null && episode != null) {
                        // A series group or folder queue from Discover: the entry for this episode number.
                        RclonePlaylist.streamGroup(file, season, episode, type)
                    } else {
                        // A file opened from Discover: it is the one stream, no matching needed.
                        RcloneStreamSource.groupForFile(file, type)
                    }
                } else {
                    val meta = MetaDetailsRepository.peek(type, metaId) ?: return@launch
                    val year = meta.releaseInfo?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }
                    val isEpisode = type != "movie" && episode != null
                    val query = RcloneStreamQuery(
                        title = meta.name,
                        year = if (isEpisode) null else year,
                        season = if (isEpisode) season else null,
                        episode = if (isEpisode) episode else null,
                        metaId = metaId,
                    )
                    RcloneStreamSource.group(query, type)
                } ?: return@launch
                _uiState.update { current ->
                    if (current.requestToken != requestToken) return@update current
                    current.copy(
                        groups = StreamAutoPlaySelector.orderAddonStreams(
                            groups = current.groups.filterNot { it.isRcloneSource } + group,
                            installedOrder = emptyList(),
                        ),
                        activeAddonIds = current.activeAddonIds + RCLONE_ADDON_ID,
                        emptyStateReason = null,
                    )
                }
                result.complete(group)
            } finally {
                // Null when there was no group, and when the job was cancelled; a no-op after the group was handed over.
                result.complete(null)
            }
        }
        return result
    }

    private fun findDownloadedStreamGroup(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
    ): AddonStreamGroup? {
        DownloadsRepository.ensureLoaded()
        val downloadedItem = DownloadsRepository.findPlayableDownload(
            parentMetaId = parentMetaId ?: videoId,
            seasonNumber = season,
            episodeNumber = episode,
            videoId = videoId,
        )
        val providerLabel = runBlocking { getString(Res.string.provider_downloaded) }
        val localUri = downloadedItem?.let { DownloadsRepository.playableLocalFileUri(it) }
        val playable = if (downloadedItem != null && localUri != null) {
            downloadedItem.toLocalStream(localUri = localUri, type = type, providerLabel = providerLabel)
        } else {
            null
        }
        // fork:hotfix451: a direct-link download lists its own file, running file and link for as long as it exists
        val own = ForkOwnSource.streams(
            items = DownloadsRepository.uiState.value.items,
            parentMetaId = parentMetaId ?: videoId,
            videoId = videoId,
            season = season,
            episode = episode,
            type = type,
            labels = ForkOwnSource.Labels(
                downloaded = providerLabel,
                directLink = runBlocking { getString(Res.string.own_source_direct_link) },
                downloading = runBlocking { getString(Res.string.download_live_downloading) },
            ),
            localUriOf = { DownloadsRepository.playableLocalFileUri(it) },
        )
        val streams = (listOfNotNull(playable) + own).distinctBy { it.url }
        if (streams.isEmpty()) return null
        return AddonStreamGroup(
            addonName = DOWNLOADED_ADDON_ID,
            addonId = DOWNLOADED_ADDON_ID,
            streams = streams,
            isLoading = false,
        )
    }
}

/**
 * [this] with the downloaded group replaced by [group] (null removes it), for the request [token] only. The group
 * sits first; a page left with nothing to list says so, one that gets its first row drops the empty message. // fork:follow452
 */
internal fun StreamsUiState.withDownloadedGroup(token: String, group: AddonStreamGroup?): StreamsUiState {
    if (requestToken != token || isDirectAutoPlayFlow) return this
    if (groups.firstOrNull { it.isLocalDownload } == group) return this
    val rest = groups.filterNot { it.isLocalDownload }
    val updated = listOfNotNull(group) + rest
    return copy(
        groups = updated,
        activeAddonIds = if (group != null) activeAddonIds + DOWNLOADED_ADDON_ID else activeAddonIds - DOWNLOADED_ADDON_ID,
        emptyStateReason = if (emptyStateReason != null || group == null) updated.toEmptyStateReason(anyLoading = isAnyLoading) else null,
        selectedFilter = if (group == null && selectedFilter == DOWNLOADED_ADDON_ID) null else selectedFilter,
    )
}

private const val SMART_AUTOPLAY_UNLIMITED_WAIT_MS = 60_000L // fork:streams:smart-autoplay

/** How long auto-play waits for the local rclone index before it goes on with the addons. */
private const val RCLONE_AUTOPLAY_WAIT_MS = 500L

/** How long a cloud file's page waits for its one stream (the index read plus the local server start). */
private const val RCLONE_FILE_WAIT_MS = 20_000L

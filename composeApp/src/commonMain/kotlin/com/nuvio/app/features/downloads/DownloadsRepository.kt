package com.nuvio.app.features.downloads

import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.fork.ForkDownloadGate
import com.nuvio.app.features.fork.ForkResumeHooks
import com.nuvio.app.features.fork.activeStreamDownload
import com.nuvio.app.features.fork.activeUrlDownload
import com.nuvio.app.features.fork.ForkStreamKeys
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.rclone.RcloneDownloads
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.webresolver.hasArchiveFileName
import com.nuvio.app.features.webresolver.hasMediaFileName
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.archive.ArchiveJobs
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.SiblingFile
import com.nuvio.app.features.archive.ArchivePlanHandoff
import com.nuvio.app.features.archive.ArchiveAutoExtract
import com.nuvio.app.features.archive.pick.ArchiveEntrySubtitles
import com.nuvio.app.features.archive.pick.ArchivePick
import com.nuvio.app.features.archive.pick.ArchiveSubtitleTemp
import com.nuvio.app.features.archive.ExtractedVideo
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    /** The stored list; every decision in this file reads it. */
    private val _uiState = MutableStateFlow(DownloadsUiState())

    /** What the screens read: the stored list with running archive extractions shown as progress. */
    private val _display = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _display.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** App-lifetime scope for work a screen starts but must not lose when the screen closes (the enqueue behind a Download tap). */
    internal val appScope: CoroutineScope get() = scope
    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    // Loaded only once the stored downloads are parsed and published, so no reader sees an empty list that a save would then write over the file.
    private val loader = LoadOnce {
        loadFromDisk()
        // Subtitle files an earlier run left from playing out of an archive.
        ArchiveSubtitleTemp.sweep()
        observeInputs()
        backfillSkipIntervals()
        backfillArtwork() // fork:downloads:artwork
        // Extractions that were running when the app closed continue (one stored string read when there are none).
        ArchiveJobs.resumePending()
    }
    private val hasLoaded: Boolean get() = loader.isLoaded

    /** The profile whose list is in [_uiState]; a transfer remembers the one it started under. */
    private var loadedProfileId = 0
    private var isObservingInputs = false
    private var nextDownloadOrdinal = 0L
    private val lastProgressPersistAt = mutableMapOf<String, Long>()
    private val metadata = TorrentMetadataTracker(
        scope = scope,
        resolve = { DownloadsPlatformDownloader.prepareTorrent(it) },
        discard = { DownloadsPlatformDownloader.discardTorrent(it) },
        onResolved = { advanceDownloadQueue() },
        onFailed = { item, message -> failMetadata(item, message) },
    )

    /** Queued torrents whose metadata is still being fetched; the rows show "fetching info". */
    val metadataPending: StateFlow<Set<String>> = metadata.pending

    /** [ensureLoaded] with the disk read off the main thread; concurrent callers wait for the one load. */
    suspend fun ensureLoadedOffMain() {
        if (hasLoaded) return
        withContext(Dispatchers.IO) { ensureLoaded() }
    }

    /** One load for every caller on any thread: the others wait and return with the list in place. */
    fun ensureLoaded() = loader.ensure()

    /** Starts again the downloads paused for a missing folder, once it can be written (card back, access given again). */
    private fun resumeFolderPaused() {
        val ids = folderPausedToResume(_uiState.value.items, DownloadsPlatformDownloader.downloadFolderAvailable())
        if (ids.isNotEmpty()) resumeDownloads(ids)
    }

    /** Restarts queued downloads when limits or network transport allow them again. */
    private fun observeInputs() {
        if (isObservingInputs) return
        isObservingInputs = true
        var lastAllowMobile: Boolean? = null
        combine(DownloadsSettingsRepository.concurrencyLimits, DownloadsSettingsRepository.allowMobileDataDownloads, DownloadNetworkGuard.transportState) { limits, allowMobile, _ ->
            Triple(limits, allowMobile, isDownloadNetworkAllowed())
        }
            .distinctUntilChanged()
            .onEach { (_, allowMobile, networkAllowed) ->
                if (!hasLoaded) return@onEach
                // Running transfers keep the network rule they started with, so restart them when it
                // changes. Where a restart loses progress (iOS), only do so when the rule gets stricter.
                val ruleChanged = lastAllowMobile != null && lastAllowMobile != allowMobile
                val becameWifiOnly = lastAllowMobile == true && !allowMobile
                lastAllowMobile = allowMobile
                if (!networkAllowed || becameWifiOnly || (ruleChanged && DownloadsPlatformDownloader.restartKeepsProgress)) {
                    val runningIds = _uiState.value.items
                        .filter { it.status == DownloadStatus.Downloading }
                        .mapTo(mutableSetOf()) { it.id }
                    setStatus(runningIds, DownloadStatus.Queued)
                }
                advanceDownloadQueue()
            }
            .launchIn(scope)
        DownloadsSettingsRepository.downloadLocationUri
            .onEach { if (hasLoaded) resumeFolderPaused() }
            .launchIn(scope)
        AppForegroundMonitor.events()
            .onEach { visibility ->
                if (visibility == AppVisibility.Foreground && hasLoaded) {
                    resumeFolderPaused()
                    advanceDownloadQueue()
                    backfillSkipIntervals()
                    backfillArtwork() // fork:downloads:artwork
                }
            }
            .launchIn(scope)
    }

    /**
     * Shows the new profile's list. Transfers stay with the profile that started them: they keep
     * running, and when one ends while another profile is loaded its result goes to its own list
     * (see [mutateOwned]).
     */
    fun onProfileChanged() {
        loadFromDisk()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    /**
     * Resets in-memory state on sign-out. Must not write storage: by the time this runs the
     * active profile has already been reset, so a write would land on another profile's key.
     * Unfinished records for every profile are removed by the platform storage wipe.
     */
    fun clearLocalState() {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        lastProgressPersistAt.clear()
        loader.reset()
        metadata.clear()
        _hasUnseenCompleted.value = false
        OfflineMetadataRepository.clear()
        setStoredState(DownloadsUiState())
        notifyLiveStatusPlatform()
    }

    fun getOfflineMetadata(showId: String): StoredOfflineMeta? {
        ensureLoaded()
        return OfflineMetadataRepository[showId]
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.firstNotNullOfOrNull { item ->
            if (item.videoId == normalizedVideoId) item.playableOrReplaced() else null
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        return selectPlayableDownload(
            items = _uiState.value.items,
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            videoId = videoId,
            resolve = { it.playableOrReplaced() },
        )
    }

    /**
     * The finished download for a title and the URI that plays it, or null. The file checks (a `content:`
     * document answers through its provider) run off the main thread; only the record update, which
     * [playableLocalFileUri] does inline, is applied back on the caller's thread. Call from the main thread.
     */
    internal suspend fun findPlayableLocalDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): PlayableLocalDownload? {
        ensureLoaded()
        val items = _uiState.value.items
        val startedAt = DownloadsClock.nowEpochMs()
        val found = withContext(Dispatchers.Default) {
            // The file check is part of the choice, so a missing file moves on to the next item of the slot.
            var uri: String? = null
            val item = selectPlayableDownload(items, parentMetaId, seasonNumber, episodeNumber, videoId) { candidate ->
                val playable = candidate.playableOrReplaced() ?: return@selectPlayableDownload null
                uri = DownloadsPlatformDownloader.resolveLocalFileUri(playable.localFileUri, playable.fileName)
                playable.takeIf { uri != null }
            } ?: return@withContext null
            PlayableLocalDownload(item, checkNotNull(uri))
        }
        val tookMs = DownloadsClock.nowEpochMs() - startedAt
        if (found != null) {
            InAppLogger.info(
                "Downloads",
                "local source resolved in $tookMs ms scheme=${found.uri.substringBefore(':')} videoId=${found.item.videoId}",
            )
            adoptResolvedUri(found.item, found.uri)
        }
        return found
    }

    /** [playableLocalFileUri] with the file check off the main thread. Call from the main thread. */
    /** The finished download whose local file is [uri] (as the Downloaded badge and row stream it), or null. */
    internal suspend fun completedItemForLocalUri(uri: String): DownloadItem? {
        ensureLoaded()
        return withContext(Dispatchers.Default) {
            val done = _uiState.value.items.filter { it.status == DownloadStatus.Completed }
            // The stored uri first (no file access); resolving each item's uri can be a document-provider query.
            done.firstOrNull { it.localFileUri == uri }
                ?: done.firstOrNull { DownloadsPlatformDownloader.resolveLocalFileUri(it.localFileUri, it.fileName) == uri }
        }
    }

    internal suspend fun resolvePlayableUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val uri = withContext(Dispatchers.Default) {
            DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName)
        } ?: return null
        adoptResolvedUri(item, uri)
        return uri
    }

    private fun adoptResolvedUri(item: DownloadItem, resolvedUri: String) {
        if (resolvedUri == item.localFileUri) return
        mutateItem(item.id) { current ->
            if (current.fileName == item.fileName) {
                current.copy(localFileUri = resolvedUri, updatedAtEpochMs = DownloadsClock.nowEpochMs())
            } else {
                current
            }
        }
    }

    /** A finished download in a picked folder whose access grant is gone. */
    fun isFolderAccessLost(item: DownloadItem): Boolean =
        folderAccessLost(item, _uiState.value.items) { other ->
            DownloadsPlatformDownloader.resolveLocalFileUri(other.localFileUri, other.fileName) != null
        }

    fun findFolderAccessLostDownload(
        parentMetaId: String,
        seasonNumber: Int?,
        episodeNumber: Int?,
        videoId: String?,
    ): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        return _uiState.value.items.firstOrNull { item ->
            val matches = if (normalizedVideoId.isNotBlank() && item.videoId == normalizedVideoId) {
                true
            } else {
                item.parentMetaId == parentMetaId.trim() &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber
            }
            matches && isFolderAccessLost(item)
        }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        adoptResolvedUri(item, resolvedUri)

        return resolvedUri
    }

    fun enqueueFromStream(
        contentType: String,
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
        stream: StreamItem,
        episodeOverview: String? = null,
        showMeta: MetaDetails? = null,
        archivePick: ArchivePick? = null,
    ): DownloadEnqueueResult { // fork:downloads:single-flight (one download per stream; a second tap is ignored)
        ensureLoaded()
        val streamKey = ForkStreamKeys.of(stream)
        val result = ForkDownloadGate.atomically {
            val running = activeStreamDownload(_uiState.value.items, videoId, streamKey)
            if (running != null) {
                if (running.status == DownloadStatus.Paused) resumeDownload(running.id) // fork:downloads:resume-paused
                DownloadEnqueueResult.Started
            } else {
                enqueueFromStreamCore(
                    contentType, videoId, parentMetaId, parentMetaType, title, logo,
                    poster ?: showMeta?.poster ?: OfflineMetadataRepository[parentMetaId]?.poster, // fork:downloads:artwork
                    background, seasonNumber, episodeNumber, episodeTitle, episodeThumbnail, stream, episodeOverview, showMeta, archivePick,
                )
            }
        }
        ForkDownloadGate.flights.release(ForkDownloadGate.streamTapKey(videoId, streamKey))
        return result
    }

    private fun enqueueFromStreamCore(
        contentType: String,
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
        stream: StreamItem,
        episodeOverview: String? = null,
        showMeta: MetaDetails? = null,
        /** One video of an archive link: only its bytes are fetched, and the file is named after it. */
        archivePick: ArchivePick? = null,
    ): DownloadEnqueueResult {
        ensureLoaded()

        val directUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        // A torrent has no link of its own; the P2P engine serves its file while the download runs.
        val torrent = if (directUrl == null) stream.torrentDownloadSource() else null
        if (directUrl == null && torrent == null) return DownloadEnqueueResult.MissingUrl
        if (torrent != null) {
            if (!torrentDownloadsSupported()) return DownloadEnqueueResult.UnsupportedFormat
            P2pSettingsRepository.ensureLoaded()
            if (!P2pSettingsRepository.uiState.value.p2pEnabled) return DownloadEnqueueResult.P2pDisabled
        }
        val sourceUrl = directUrl ?: checkNotNull(torrent).placeholderUrl()

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if ((torrent == null && !sourceUrl.isSupportedDownloadUrl()) || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        updateOfflineMetadata(
            meta = showMeta,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            videoId = videoId,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            episodeOverview = episodeOverview,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
        val resolvedEpisodeThumbnail = episodeThumbnail ?: showMeta?.videos
            ?.firstOrNull { it.season == seasonNumber && it.episode == episodeNumber }
            ?.thumbnail

        val existing = _uiState.value.items.firstOrNull { it.logicalContentKey == logicalKey }
        val replacementKind = planReplacement(
            existing = existing,
            existingHasPlayableFile = existing?.hasPlayableLocalFile() == true,
            newIsTorrent = torrent != null,
        )
        val replacement = replaceExistingDownload(existing, replacementKind)
        val replacedExisting = replacement != null
        val currentItems = _uiState.value.items.toMutableList()
        replacement?.let { currentItems.removeAll { item -> item.id == it.id } }
        val downloadId = nextDownloadId(now)
        val fileName = buildFileName(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            fallbackTitle = stream.streamLabel,
            sourceUrl = torrent?.let { it.filename ?: "video.mkv" } ?: archivePick?.entry?.path ?: sourceUrl,
            sourceFileName = stream.behaviorHints.filename,
            downloadId = downloadId,
        )

        // A source that plays from a seek cache hands that file over: the download starts where the cache is.
        val seeded = if (torrent == null && replacementKind != ReplacementKind.AdoptPartial) {
            SeekCaches.claimForDownload(sourceUrl, fileName) {
                _uiState.value.items.firstOrNull { it.id == downloadId }?.status == DownloadStatus.Downloading
            }
        } else null

        val queuedItem = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = resolvedEpisodeThumbnail,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            sourceStreamKey = ForkStreamKeys.of(stream), // fork:streams:source-key
            bingeGroup = stream.behaviorHints.bingeGroup?.trim()?.takeIf { it.isNotEmpty() },
            sourceUrl = sourceUrl,
            torrent = torrent,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            subtitleRequests = addonSubtitleRequests(
                type = contentType,
                videoId = videoId,
                extras = SubtitleRequestExtras.from(stream.behaviorHints, torrent?.filename ?: directUrl),
            ),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Queued,
            downloadedBytes = if (replacementKind == ReplacementKind.AdoptPartial && existing != null) {
                adoptedStartBytes(
                    existing.downloadedBytes,
                    DownloadsPlatformDownloader.partialFileLocation(existing.fileName)?.safeBytes?.invoke(),
                )
            } else seeded?.first ?: 0L,
            totalBytes = if (replacementKind == ReplacementKind.AdoptPartial) existing?.totalBytes else seeded?.second,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            // A finished file stays until this download completes; an unfinished one hands on what it
            // keeps for it (a re-download in progress keeps protecting its own old file).
            replaces = if (replacementKind == ReplacementKind.KeepOldUntilDone) existing else existing?.replaces,
            resumeFromFileName = if (replacementKind == ReplacementKind.AdoptPartial) existing?.fileName else null,
        )
        // Stored before the queue can start it: the transfer reads the plan when it begins.
        if (archivePick != null) {
            archivePick.plan?.let { ArchivePlanHandoff.put(downloadId, it) }
            ArchiveEntrySubtitles.stash(downloadId, archivePick.subtitles)
        }
        currentItems.add(0, queuedItem)
        publish(currentItems)
        persist(writeThrough = true) // a kill right after the tap must not lose the queued item
        advanceDownloadQueue()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: queuedItem

        return if (item.status == DownloadStatus.Queued) {
            DownloadEnqueueResult.Queued
        } else if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }

    /**
     * Downloads a bare link (the in-app browser's Download): no title or meta ids, the file is named after
     * [fileName] (a Content-Disposition or URL name). A finished archive goes through [ArchiveAutoExtract]
     * like any other download.
     */
    fun enqueueFromUrl(url: String, headers: Map<String, String>, fileName: String?, artwork: UrlDownloadArtwork? = null): DownloadEnqueueResult { // fork:downloads:single-flight fork:poster:artwork
        ensureLoaded()
        val result = ForkDownloadGate.atomically {
            val running = activeUrlDownload(_uiState.value.items, url)
            if (running != null) {
                if (running.status == DownloadStatus.Paused) resumeDownload(running.id) // fork:downloads:resume-paused
                DownloadEnqueueResult.Started
            } else {
                enqueueFromUrlCore(url, headers, fileName, artwork)
            }
        }
        ForkDownloadGate.flights.release(ForkDownloadGate.urlTapKey(url))
        return result
    }

    private fun enqueueFromUrlCore(url: String, headers: Map<String, String>, fileName: String?, artwork: UrlDownloadArtwork?): DownloadEnqueueResult {
        ensureLoaded()
        val sourceUrl = url.trim()
        if (!sourceUrl.isSupportedDownloadUrl()) return DownloadEnqueueResult.UnsupportedFormat
        val now = DownloadsClock.nowEpochMs()
        // fork:resume:attach: the same file again under a new link continues the unfinished one instead of starting over.
        pickPartialToAttach(_uiState.value.items, urlDownloadShownName(sourceUrl, fileName), sourceUrl)?.let { partial ->
            attachSource(partial.id, sourceUrl, sanitizeRequestHeaders(headers))
            return DownloadEnqueueResult.Started
        }
        val queuedItem = buildUrlDownloadItem(nextDownloadId(now), sourceUrl, headers, fileName, now, artwork) // fork:poster:artwork
        val currentItems = _uiState.value.items.toMutableList()
        currentItems.add(0, queuedItem)
        publish(currentItems)
        persist()
        advanceDownloadQueue()
        val item = _uiState.value.items.firstOrNull { it.id == queuedItem.id } ?: queuedItem
        return if (item.status == DownloadStatus.Queued) DownloadEnqueueResult.Queued else DownloadEnqueueResult.Started
    }

    private fun updateOfflineMetadata(
        meta: MetaDetails?, parentMetaId: String, parentMetaType: String, title: String,
        logo: String?, poster: String?, background: String?, videoId: String, episodeTitle: String?,
        episodeThumbnail: String?, episodeOverview: String?, seasonNumber: Int?, episodeNumber: Int?,
    ) {
        if (meta != null) {
            OfflineMetadataRepository.merge(meta)
        } else {
            OfflineMetadataRepository.recordBasic(
                showId = parentMetaId, type = parentMetaType, title = title, logo = logo,
                poster = poster, background = background,
                episode = if (seasonNumber != null && episodeNumber != null) StoredDownloadedVideoMeta(
                    id = videoId, title = episodeTitle.orEmpty(), thumbnail = episodeThumbnail,
                    season = seasonNumber, episode = episodeNumber, overview = episodeOverview,
                ) else null,
            )
        }
    }

    /**
     * Takes [existing] out of the queue for a new download of the same content. Nothing of a finished
     * file is deleted here: the new download carries it and removes it only once it has completed.
     * An unfinished download's partial file is kept when the new source may continue it.
     */
    private fun replaceExistingDownload(existing: DownloadItem?, kind: ReplacementKind): DownloadItem? {
        if (existing == null || kind == ReplacementKind.None) return null
        dropHandle(existing.id)?.cancel()
        when (kind) {
            ReplacementKind.KeepOldUntilDone, ReplacementKind.AdoptPartial -> Unit
            else -> {
                DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
                DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            }
        }
        return existing
    }

    /** Deletes the file a finished re-download replaced; the new file is already in place. */
    private fun deleteReplacedFile(old: DownloadItem, keepUri: String?) {
        val oldUri = DownloadsPlatformDownloader.resolveLocalFileUri(old.localFileUri, old.fileName) ?: old.localFileUri
        if (oldUri != null && oldUri != keepUri) DownloadsPlatformDownloader.removeFile(oldUri)
        DownloadsPlatformDownloader.removePartialFile(old.fileName)
    }

    private fun DownloadItem.playableOrReplaced(): DownloadItem? = when {
        hasPlayableLocalFile() -> this
        replaces?.hasPlayableLocalFile() == true -> replaces
        else -> null
    }

    /** Starts queued downloads until the concurrency limits or network policy stop it. */
    fun advanceDownloadQueue() {
        ensureLoaded()
        val policy = DownloadQueuePolicy.current()
        val items = _uiState.value.items.toMutableList()
        // Every queued torrent gets its metadata looked up, a few at a time; only ready ones start.
        if (policy.isNetworkAllowed) {
            metadata.request(items.filter { it.status == DownloadStatus.Queued }.sortedWith(downloadQueueOrder))
        }
        val now = DownloadsClock.nowEpochMs()
        val started = policy.startable(items, metadata::isReady).map { next ->
            next.copy(status = DownloadStatus.Downloading, updatedAtEpochMs = now, errorMessage = null)
        }
        if (started.isNotEmpty()) {
            val byId = started.associateBy { it.id }
            publish(items.map { byId[it.id] ?: it })
            persist()
            started.forEach { metadata.consume(it.id) }
            started.forEach(::startDownload)
        } else {
            logStalledQueue(policy, items)
        }
        if (items.any { it.status == DownloadStatus.Queued }) ensureQueueWatchdog()
    }

    private fun logStalledQueue(policy: DownloadQueuePolicy, items: List<DownloadItem>) {
        val queued = items.filter { it.status == DownloadStatus.Queued }
        if (queued.isEmpty()) return
        val running = items.count { it.status == DownloadStatus.Downloading }
        val reasons = queued.joinToString { "${it.id}=${policy.skipReason(it, items, metadata::isReady)}" }
        InAppLogger.debug(
            "Downloads/Queue",
            "nothing started: running=$running limit=${policy.maxDownloads} queued=${queued.size} [$reasons]",
        )
    }

    private var watchdogJob: Job? = null

    /**
     * Keeps the queue moving whatever stalled it: while anything is Queued and a slot is free it
     * advances every [QUEUE_WATCHDOG_INTERVAL_MS]. One job; it ends when nothing is queued.
     */
    private fun ensureQueueWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = scope.launch {
            while (true) {
                delay(QUEUE_WATCHDOG_INTERVAL_MS)
                val items = _uiState.value.items
                if (items.none { it.status == DownloadStatus.Queued }) break
                val running = items.count { it.status == DownloadStatus.Downloading }
                if (running < DownloadQueuePolicy.current().maxDownloads) advanceDownloadQueue()
            }
        }
    }

    /** A queued torrent's metadata could not be had: it fails, and the queue moves on. */
    private fun failMetadata(item: DownloadItem, message: String) {
        mutateItem(item.id) { current ->
            if (current.status != DownloadStatus.Queued) {
                current
            } else {
                current.copy(
                    status = DownloadStatus.Failed,
                    errorMessage = message,
                    updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                )
            }
        }
        advanceDownloadQueue()
    }

    fun pauseDownload(downloadId: String) {
        pauseDownloads(listOf(downloadId))
    }

    fun pauseActiveDownloads() {
        pauseActiveDownloadsMatching { true }
    }

    /** Pauses the download if it is running or queued; otherwise resumes or retries it. */
    fun togglePause(downloadId: String) {
        ensureLoaded()
        // An unpack shown as a download cannot be paused; its button cancels it.
        if (ArchiveJobs.isRunning(downloadId)) {
            ArchiveJobs.cancel(downloadId)
            return
        }
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.isActive) pauseDownload(downloadId) else resumeDownload(downloadId)
    }

    /** Pauses every active episode of [showId], or resumes them all when none is active. */
    fun toggleShowPause(showId: String) {
        val isAnyActive = _uiState.value.items.any { it.parentMetaId == showId && it.isActive }
        if (isAnyActive) pauseActiveDownloadsMatching { it.parentMetaId == showId } else resumeOrRetrySeriesDownloads(showId)
    }

    /** Pauses every matching active item in one update before advancing the queue. */
    private fun pauseActiveDownloadsMatching(predicate: (DownloadItem) -> Boolean) {
        ensureLoaded()
        val current = _uiState.value.items
        val targets = current.filter { it.isActive && predicate(it) }
        if (targets.isEmpty()) return
        val ids = targets.mapTo(mutableSetOf()) { it.id }
        setStatus(ids, DownloadStatus.Paused)
        advanceDownloadQueue()
    }

    private fun setStatus(ids: Set<String>, status: DownloadStatus) {
        if (ids.isEmpty()) return
        val current = _uiState.value.items
        ids.forEach { dropHandle(it)?.cancel() }
        val now = DownloadsClock.nowEpochMs()
        publish(current.map { item ->
            if (item.id in ids) item.copy(status = status, updatedAtEpochMs = now, errorMessage = null) else item
        })
        persist()
    }

    /** Resumes paused episodes of [seriesId] and retries its failed ones. */
    private fun resumeOrRetrySeriesDownloads(seriesId: String) {
        ensureLoaded()
        _uiState.value.items
            .filter { it.parentMetaId == seriesId && it.isResumable }
            .map { it.id }
            .let(::resumeDownloads)
    }

    /** Resumes every paused download and retries every failed one. */
    fun resumeOrRetryAllDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.isResumable }
            .map { it.id }
            .let(::resumeDownloads)
    }

    fun resumePausedDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused }
            .map { it.id }
            .forEach(::resumeDownload)
    }

    fun resumeDownload(downloadId: String) {
        resumeDownloads(listOf(downloadId))
    }

    /** Requeues paused and failed downloads; the queue starts items in persisted creation order. */
    fun resumeDownloads(ids: Collection<String>) {
        ensureLoaded()
        val current = _uiState.value.items
        val itemsById = current.associateBy { it.id }
        val toResume = ids.distinct().mapNotNull { itemsById[it] }.filter { it.isResumable }
        if (toResume.isEmpty()) return

        val now = DownloadsClock.nowEpochMs()
        val resetById = toResume.associate { item ->
            val reset = item.copy(
                status = DownloadStatus.Queued,
                errorMessage = null,
                localFileUri = null,
                updatedAtEpochMs = now,
            )
            item.id to reset
        }

        publish(current.map { resetById[it.id] ?: it })
        persist()
        advanceDownloadQueue()
    }

    /**
     * Points a failed download at the file a web page led to ([url] with the [headers] its request
     * needs) and queues it again. The old link was a landing page, so any partial file is dropped and
     * the file name takes the new link's extension.
     */
    fun retryWithSource(downloadId: String, url: String, headers: Map<String, String>) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId && it.status == DownloadStatus.Failed } ?: return
        if (!url.isSupportedDownloadUrl()) return
        val extension = url.fileExtensionFromUrl()?.takeIf { hasMediaFileName("file.$it") || hasArchiveFileName("file.$it") } ?: "mp4"
        // fork:resume:web-retry: a partial of the same kind of file is kept and checked against the new link; the
        // landing page of the old link never wrote one.
        val keepPartial = item.downloadedBytes > 0L && (item.totalBytes ?: 0L) > 0L &&
            item.fileName.substringAfterLast('.', "").equals(extension, ignoreCase = true)
        if (keepPartial) {
            attachSource(downloadId, url, headers)
            return
        }
        DownloadsPlatformDownloader.removePartialFile(item.fileName)
        replaceItem(
            item.copy(
                sourceUrl = url,
                sourceHeaders = headers,
                fileName = "${item.fileName.substringBeforeLast('.')}.$extension",
            ),
        )
        resumeDownload(downloadId)
    }

    /**
     * fork:resume:attach — points an unfinished download at another link for the same file and queues it again. The file
     * name stays, so the partial file and the finished ranges stay; the transfer checks the new link serves the same
     * bytes before it writes anything (length, validator, a sample of what is on disk).
     */
    internal fun attachSource(downloadId: String, url: String, headers: Map<String, String>) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId && it.isResumable } ?: return
        dropHandle(downloadId)?.cancel()
        replaceItem(item.withNewSource(url, headers, DownloadsClock.nowEpochMs()))
        persist()
        advanceDownloadQueue()
    }

    private val reresolveGate = ReresolveGate()

    /**
     * fork:resume:refresh — looks up the current link of [downloadId]'s source and continues with it. [automatic] is the
     * expired-link path (once per failure); otherwise it is the user's Refresh link. [onDone] gets whether a link was found.
     */
    internal fun refreshLink(downloadId: String, automatic: Boolean, onDone: (Boolean) -> Unit = {}) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId }?.takeIf { it.canRefreshLink() } ?: return onDone(false)
        if (automatic && !reresolveGate.tryAcquire(downloadId, item.downloadedBytes)) return onDone(false)
        scope.launch {
            val stream = runCatching { ForkResumeHooks.freshStream(item) }.getOrNull()
            val url = stream?.playableDirectUrl?.trim()?.takeIf { it.isNotBlank() }
            val current = _uiState.value.items.firstOrNull { it.id == downloadId }
            if (stream == null || url == null || current == null || !current.isResumable) {
                onDone(false)
                return@launch
            }
            attachSource(downloadId, url, sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request))
            onDone(true)
        }
    }

    /** fork:resume:other-file — the user confirmed: drop the partial file of a download whose new link is another file. */
    internal fun startOver(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId && it.isResumable } ?: return
        DownloadsPlatformDownloader.removePartialFile(item.fileName)
        replaceItem(item.copy(downloadedBytes = 0L, resumeFromFileName = null, errorMessage = null))
        resumeDownload(downloadId)
    }

    fun pauseDownloads(downloadIds: Collection<String>) {
        pauseActiveDownloadsMatching { it.id in downloadIds }
    }

    internal fun reattachBackgroundDownload(downloadId: String) {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        dropHandle(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun cancelDownload(downloadId: String) {
        cancelDownloads(listOf(downloadId))
    }

    fun cancelDownloads(downloadIds: Collection<String>) {
        ensureLoaded()
        val ids = downloadIds.toSet()
        val current = _uiState.value.items
        val targets = current.filter { it.id in ids }
        if (targets.isEmpty()) return
        targets.forEach { item ->
            dropHandle(item.id)?.cancel()
            ArchiveEntrySubtitles.discard(item.id)
        }
        // A cancelled re-download gives its old, still playable file back.
        val restored = targets.mapNotNull { it.replaces }
            .filter { old -> current.none { it.id == old.id } }
        val remainingItems = current.filterNot { it.id in ids } + restored
        targets.map { it.parentMetaId }.distinct().forEach { parentId ->
            if (remainingItems.none { it.parentMetaId == parentId }) {
                OfflineMetadataRepository.remove(parentId)
                // Its Continue Watching card would point at a file that is gone.
                if (parentId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX)) WatchProgressRepository.removeProgress(parentId)
            }
        }
        val wasDownloading = targets.any { it.status == DownloadStatus.Downloading }
        publish(remainingItems)
        persist()
        // File and document-provider deletes can be slow: they run off the main thread, and the queue only
        // moves on once they are done so a next download never meets a file that is still being removed.
        scope.launch {
            withContext(Dispatchers.Default) {
                // Deleting is explicit intent: an unpack of the record stops and the video it made goes with it.
                val kept = remainingItems.mapNotNullTo(HashSet()) { it.localFileUri }
                targets.forEach { item -> ArchiveJobs.discard(item.id, kept) }
                targets.forEach { item ->
                    val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) ?: item.localFileUri
                    DownloadsPlatformDownloader.partialFileLocation(item.fileName)?.let { GrowingLocalFiles.remove(it.finalUri) }
                    DownloadsPlatformDownloader.removeFile(uri)
                    DownloadsPlatformDownloader.removePartialFile(item.fileName)
                }
            }
            if (wasDownloading) {
                advanceDownloadQueue()
            }
        }
    }

    private fun loadFromDisk() {
        relinkQueue.clear()
        OfflineMetadataRepository.reload()
        _hasUnseenCompleted.value = false
        loadedProfileId = ProfileRepository.activeProfileId
        val payload = DownloadsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            OfflineMetadataRepository.ensureLoaded()
            setStoredState(DownloadsUiState())
            OfflineMetadataRepository.setDownloads(emptyList())
            notifyLiveStatusPlatform()
            DownloadsPlatformDownloader.discardStaleTransferFiles(otherProfilesItems())
            return
        }

        val checked = DownloadsCodec.decodeChecked(payload)
        // Anything that did not decode would be gone after the next save; keep the raw text once.
        if (checked.droppedItems > 0) {
            DownloadsStorage.backupUnreadablePayload(loadedProfileId, payload)
        }
        val decoded = checked.payload
        OfflineMetadataRepository.migrateLegacy(decoded.showMetadata)

        var shouldPersistNormalized = false
        val normalized = decoded.items
            .map { item ->
                // A transfer that kept running while another profile was loaded is still ours.
                val statusNormalized = if (item.status == DownloadStatus.Downloading && item.id in activeHandles) {
                    item
                } else {
                    DownloadsPlatformDownloader.restoreItem(item)
                }

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                // A re-download that finished while its profile was not loaded never got to remove the file it replaced.
                val finishedReplacement = localUriNormalized.takeIf {
                    it.status == DownloadStatus.Completed && it.replaces != null && it.hasPlayableLocalFile()
                }
                val replacementDone = finishedReplacement?.let { done ->
                    deleteReplacedFile(checkNotNull(done.replaces), keepUri = done.localFileUri)
                    done.copy(replaces = null, resumeFromFileName = null)
                } ?: localUriNormalized
                if (replacementDone != item) {
                    shouldPersistNormalized = true
                }
                replacementDone
            }

        val restorePolicy = DownloadQueuePolicy.current()
        val keptDownloading = mutableListOf<DownloadItem>()

        val queuedNormalized = normalized.map { item ->
            if (item.status == DownloadStatus.Downloading) {
                if (item.id in activeHandles) {
                    keptDownloading += item
                    item
                } else if (restorePolicy.canStart(item.showKey, keptDownloading)) {
                    keptDownloading += item
                    item
                } else {
                    shouldPersistNormalized = true
                    DownloadsPlatformDownloader.pauseRestoredItem(item)
                    item.copy(status = DownloadStatus.Queued)
                }
            } else {
                item
            }
        }

        setStoredState(DownloadsUiState(queuedNormalized))
        OfflineMetadataRepository.setDownloads(queuedNormalized)
        relinkMissingVideos()
        DownloadsPlatformDownloader.discardStaleTransferFiles(queuedNormalized + otherProfilesItems())
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        queuedNormalized
            .filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
            .forEach(::startDownload)
        advanceDownloadQueue()
    }

    /** Unfinished items stored for the profiles that are not loaded; their transfers must survive the sweep. */
    private fun otherProfilesItems(): List<DownloadItem> =
        (1..MAX_PROFILES)
            .filter { it != loadedProfileId }
            .flatMap { profileId ->
                val payload = DownloadsStorage.loadPayload(profileId).orEmpty().trim()
                if (payload.isEmpty()) emptyList() else DownloadsCodec.decodePayload(payload).items
            }

    /**
     * Applies [transform] to a download of [owner]. While [owner] is loaded that is the live list;
     * otherwise its own stored list, so a transfer that ends under another profile still lands in
     * the right place.
     */
    private fun mutateOwned(owner: Int, downloadId: String, transform: (DownloadItem) -> DownloadItem): Boolean {
        if (owner == loadedProfileId) {
            val exists = downloadById(downloadId) != null
            mutateItem(downloadId, transform)
            return exists
        }
        val payload = DownloadsStorage.loadPayload(owner).orEmpty().trim()
        if (payload.isEmpty()) return false
        var changed = false
        val checked = DownloadsCodec.decodeChecked(payload)
        if (checked.droppedItems > 0) DownloadsStorage.backupUnreadablePayload(owner, payload)
        val items = checked.payload.items.map { stored ->
            if (stored.id == downloadId) {
                changed = true
                transform(stored)
            } else {
                stored
            }
        }
        if (changed) DownloadsStorage.savePayload(owner, DownloadsCodec.encodePayload(items))
        return changed
    }

    /**
     * A cloud (rclone) file is read from the local read-only server, whose port and password change when it restarts,
     * so its address is renewed right before every start (first start, resume, retry) and then the transfer begins.
     */
    private fun startDownload(item: DownloadItem) {
        if (!RcloneDownloads.isCloudDownload(item)) {
            beginDownload(item)
            return
        }
        val owner = loadedProfileId
        scope.launch {
            val source = RcloneDownloads.freshSource(item)
            if (source == null) {
                mutateOwned(owner, item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            status = DownloadStatus.Failed,
                            errorMessage = runBlocking { getString(Res.string.rclone_download_unavailable) },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                }
                advanceDownloadQueue()
                return@launch
            }
            var renewed: DownloadItem? = null
            mutateOwned(owner, item.id) { current ->
                if (current.status != DownloadStatus.Downloading) {
                    current
                } else {
                    current.copy(sourceUrl = source.url, sourceHeaders = source.headers, sourceSubtitles = source.subtitles)
                        .also { renewed = it }
                }
            }
            renewed?.let(::beginDownload)
        }
    }

    private fun beginDownload(item: DownloadItem) {
        val request = DownloadPlatformRequest(item)
        val owner = loadedProfileId

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                if (RcloneDownloads.isCloudDownload(item)) RcloneDownloads.keepEngineAlive()
                scope.launch {
                    // Another profile is on screen; the transfer's own store keeps its progress.
                    if (owner != loadedProfileId) return@launch
                    val stampMs = DownloadsClock.nowEpochMs()
                    mutateOwned(owner, item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            DownloadSpeedStore.tracker.record(item.id, downloadedBytes.coerceAtLeast(0L), stampMs)
                            current.copy(
                                downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                                totalBytes = totalBytes?.takeIf { it > 0L },
                                updatedAtEpochMs = stampMs,
                                errorMessage = null,
                            )
                        }
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                scope.launch {
                    dropHandle(item.id)
                    var replacedOld: DownloadItem? = null
                    mutateOwned(owner, item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) return@mutateOwned current
                        replacedOld = current.replaces
                        current.copy(
                            replaces = null,
                            resumeFromFileName = null,
                            status = DownloadStatus.Completed,
                            localFileUri = localFileUri,
                            downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                                totalBytes
                            } else {
                                current.downloadedBytes
                            },
                            totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                            errorMessage = null,
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                    // The file is whole: nothing grows behind this URL any more.
                    GrowingLocalFiles.forget(localFileUri)
                    // The new file is in place and recorded; only now does the old one go.
                    replacedOld?.let { deleteReplacedFile(it, keepUri = localFileUri) }
                    advanceDownloadQueue()
                    saveSkipIntervals(item.id)
                    // A finished download that turns out to be a zip of one video is unpacked (setting).
                    ArchiveAutoExtract.afterDownload(item.id, item.title, localFileUri)
                    // An entry downloaded out of an archive brings the subtitles it came with.
                    ArchiveEntrySubtitles.afterDownload(item.id, localFileUri)
                }
            },
            onFailure = { message ->
                val failure = ForkResumeSignals.take(item.id) // fork:resume:failure
                scope.launch {
                    dropHandle(item.id)
                    mutateOwned(owner, item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            current.copy(
                                status = DownloadStatus.Failed,
                                errorMessage = if (failure == ResumeFailure.OtherFile) DOWNLOAD_OTHER_FILE else message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                    }
                    advanceDownloadQueue()
                    // fork:resume:failure: an expired link is looked up again; the partial file is kept for it.
                    if (failure == ResumeFailure.ExpiredLink && owner == loadedProfileId) refreshLink(item.id, automatic = true)
                }
            },
            onPaused = {
                scope.launch {
                    dropHandle(item.id)
                    mutateOwned(owner, item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) return@mutateOwned current
                        val folderLost = item.id in DownloadFolderWait.waiting.value
                        DownloadFolderWait.set(item.id, false)
                        current.copy(status = DownloadStatus.Paused, errorMessage = DOWNLOAD_FOLDER_UNAVAILABLE.takeIf { folderLost })
                    }
                    advanceDownloadQueue()
                }
            },
            onQueued = {
                scope.launch {
                    dropHandle(item.id)
                    mutateOwned(owner, item.id) { current ->
                        if (current.status == DownloadStatus.Downloading) current.copy(status = DownloadStatus.Queued, errorMessage = null) else current
                    }
                    // The platform bounced the start (e.g. Android 14 refuses user-initiated jobs from the
                    // background); the watchdog tries again.
                    ensureQueueWatchdog()
                }
            },
        )

        activeHandles[item.id] = handle
    }

    /** The record with [downloadId], or null. */
    internal fun downloadById(downloadId: String): DownloadItem? =
        _uiState.value.items.firstOrNull { it.id == downloadId }

    /**
     * Points a finished download at the video unpacked from its archive. Called from the extraction worker
     * thread, and returns only once the record is updated, because the archive is deleted right after.
     * The record takes the video's file name, so a moved app container (iOS) still resolves it by name. The platform
     * keys its transfer records by file name (Android: AndroidDownloadStore), so the archive's record is dropped
     * here instead of staying behind under a name no download owns (what 67d74d270 kept the old name to avoid).
     * [owner] is the profile whose list holds the record; another profile's record is updated in its stored list.
     * Returns false when no record was found: nothing is deleted then (the caller keeps video and archive, and the
     * job stays stored), since a record missing from a list can also be one that is not loaded yet.
     */
    internal fun repointToExtractedVideo(downloadId: String, video: ExtractedVideo, owner: Int): Boolean {
        val item = ownedItem(owner, downloadId) ?: return false
        // The archive is deleted right after this returns: its subtitles are read now.
        item.localFileUri?.let { archiveUri -> ArchiveEntrySubtitles.saveFromLocalArchive(archiveUri, video.uri) }
        val archiveName = item.fileName
        var adopted = false
        runBlocking {
            withContext(Dispatchers.Main.immediate) {
                adopted = mutateOwned(owner, downloadId) { current -> current.repointedTo(video, DownloadsClock.nowEpochMs()) }
                if (!adopted) return@withContext
                if (archiveName != video.fileName) {
                    scope.launch(Dispatchers.Default) { DownloadsPlatformDownloader.removePartialFile(archiveName) }
                }
                val updated = downloadById(downloadId)
                if (updated != null) {
                    scope.launch {
                        runCatching { DownloadSubtitles.prepare(updated, video.uri) }
                    }
                }
            }
        }
        return adopted
    }

    /** Whether profile [owner] still has the record [downloadId]. */
    internal fun hasRecord(owner: Int, downloadId: String): Boolean = ownedItem(owner, downloadId) != null

    /** The record [downloadId] of profile [owner]: from the loaded list, otherwise from that profile's stored list. */
    private fun ownedItem(owner: Int, downloadId: String): DownloadItem? {
        if (owner == loadedProfileId) return downloadById(downloadId)
        val payload = DownloadsStorage.loadPayload(owner).orEmpty().trim()
        if (payload.isEmpty()) return null
        return DownloadsCodec.decodePayload(payload).items.firstOrNull { it.id == downloadId }
    }

    private var skipBackfillJob: Job? = null
    private val skipBackfillTried = mutableSetOf<String>()

    /**
     * Saves skip segments for finished downloads that have none. On iOS a background transfer can
     * finish while the app is suspended, so the lookup in the completion path has no network and
     * the download would stay without segments for good. Each item is tried once per launch.
     */
    private fun backfillSkipIntervals() {
        if (skipBackfillJob?.isActive == true) return
        if (isOfflineNow()) return
        val pending = _uiState.value.items.filter { it.needsSkipBackfill && it.id !in skipBackfillTried }
        if (pending.isEmpty()) return
        // Marked before the job starts, so the set is only ever touched on the caller's thread.
        skipBackfillTried += pending.map { it.id }
        skipBackfillJob = scope.launch {
            pending.forEach { item -> saveSkipIntervals(item.id) }
        }
    }

    // region fork:downloads:artwork

    /** Downloads queued without artwork get it from their title's details (see [DownloadArtworkBackfill]). */
    private fun backfillArtwork(items: List<DownloadItem> = _uiState.value.items) {
        if (isOfflineNow()) return
        val apply: (String, ResolvedArtwork) -> Unit = { id, art -> scope.launch { setArtwork(id, art) } }
        // fork:hotfix451: once the title pages were asked, the records they had nothing for go to the name lookup
        DownloadArtworkBackfill.schedule(items, apply) { scope.launch { ForkNameArtwork.schedule(_uiState.value.items, apply) } }
        ForkNameArtwork.schedule(items, apply) // fork:downloads:name-artwork
    }

    /** Fills the artwork a record lacks; what it already has stays. */
    internal fun setArtwork(downloadId: String, art: ResolvedArtwork) {
        mutateItem(downloadId) { DownloadArtworkBackfill.merge(it, art) }
    }

    // endregion

    private fun isOfflineNow(): Boolean =
        com.nuvio.app.core.network.NetworkStatusRepository.uiState.value.condition ==
            com.nuvio.app.core.network.NetworkCondition.NoInternet

    /**
     * Keeps segments found while playing a download online. AniSkip needs the file's length, which
     * the lookup at download time does not have, so this is the only way anime gets them saved.
     */
    fun rememberSkipIntervals(videoId: String?, intervals: List<com.nuvio.app.features.player.skip.SkipInterval>) {
        if (intervals.isEmpty()) return
        val item = findPlayableDownloadByVideoId(videoId) ?: return
        val saved = intervals.map { DownloadSkipInterval(it.startTime, it.endTime, it.type, it.provider) }
        if (saved == item.skipIntervals) return
        mutateItem(item.id) { current -> current.copy(skipIntervals = saved) }
    }

    private suspend fun saveSkipIntervals(downloadId: String) {
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        val intervals = runCatching {
            withTimeoutOrNull(SKIP_INTERVAL_SAVE_TIMEOUT_MS) {
                val season = item.seasonNumber
                val episode = item.episodeNumber
                if (season != null && episode != null) {
                    SkipIntroRepository.getEpisodeSkipIntervals(
                        videoId = item.videoId,
                        season = season,
                        episode = episode,
                        imdbFromContent = item.parentMetaId.takeIf { it.startsWith("tt") },
                        requireSkipIntroEnabled = false,
                    )
                } else {
                    SkipIntroRepository.getMovieSkipIntervals(item.parentMetaId, item.videoId, requireSkipIntroEnabled = false)
                }
            }
        }.getOrNull().orEmpty()
        if (intervals.isEmpty()) return
        mutateItem(downloadId) { current ->
            current.copy(
                skipIntervals = intervals.map { DownloadSkipInterval(it.startTime, it.endTime, it.type, it.provider) },
            )
        }
    }

    /**
     * Files an episode unpacked from a season-pack archive as a finished download of [template]'s series.
     * False when that episode already has a playable file.
     */
    internal fun addExtractedEpisode(
        template: DownloadItem,
        season: Int,
        episode: Int,
        fileName: String,
        uri: String,
        bytes: Long,
    ): Boolean {
        ensureLoaded()
        val key = buildLogicalKey(parentMetaId = template.parentMetaId, seasonNumber = season, episodeNumber = episode)
        if (_uiState.value.items.any { it.logicalContentKey == key && it.id != template.id && it.hasPlayableLocalFile() }) return false
        val now = DownloadsClock.nowEpochMs()
        val id = nextDownloadId(now)
        val parent = template.parentMetaId.trim()
        val item = template.copy(
            id = id,
            videoId = if (parent.isNotEmpty()) "$parent:$season:$episode" else id,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = null,
            episodeThumbnail = null,
            torrent = null,
            subtitleRequests = emptyList(),
            sourceSubtitles = emptyList(),
            skipIntervals = emptyList(),
            localFileUri = uri,
            fileName = fileName,
            status = DownloadStatus.Completed,
            downloadedBytes = bytes,
            totalBytes = bytes,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            replaces = null,
            resumeFromFileName = null,
        )
        publish(listOf(item) + _uiState.value.items)
        persist()
        return true
    }

    private fun mutateItem(downloadId: String, transform: (DownloadItem) -> DownloadItem) {
        var changed = false
        val updated = _uiState.value.items.map { item ->
            if (item.id == downloadId) {
                changed = true
                transform(item)
            } else {
                item
            }
        }

        if (changed) {
            publish(updated)
            val item = updated.firstOrNull { it.id == downloadId }
            // A state change (done, failed, paused) is written before this returns; a progress tick is only queued.
            if (item == null || item.status != DownloadStatus.Downloading) persist(writeThrough = true)
            else if (shouldPersistProgress(item)) persist()
        }
    }

    /** Forgets a transfer's handle and its progress-save timestamp. */
    private fun dropHandle(downloadId: String): DownloadsTaskHandle? {
        lastProgressPersistAt.remove(downloadId)
        DownloadSpeedStore.tracker.forget(downloadId)
        metadata.forget(downloadId)
        return activeHandles.remove(downloadId)
    }

    private fun shouldPersistProgress(item: DownloadItem): Boolean {
        val now = DownloadsClock.nowEpochMs()
        val previous = lastProgressPersistAt[item.id] ?: 0L
        if (now - previous < PROGRESS_PERSIST_INTERVAL_MS) return false
        lastProgressPersistAt[item.id] = now
        return true
    }

    private fun replaceItem(item: DownloadItem) {
        val updated = _uiState.value.items.map { existing ->
            if (existing.id == item.id) item else existing
        }
        publish(updated)
    }

    private fun publish(items: List<DownloadItem>) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
            backfillArtwork(items) // fork:downloads:artwork
        }
        setStoredState(DownloadsUiState(items = items))
        OfflineMetadataRepository.setDownloads(items)
        notifyLiveStatusPlatform()
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_display.value.items)
        }
    }

    private fun setStoredState(state: DownloadsUiState) {
        _uiState.value = state
        _display.value = state.withExtraction(ArchiveJobs.states.value)
    }

    /** An extraction published progress (about once a second): refresh what the screens and the live status show. */
    internal fun onExtractionChanged() {
        // Called from the extraction thread; the lists and the live status are only touched on main.
        scope.launch {
            _display.value = _uiState.value.withExtraction(ArchiveJobs.states.value)
            notifyLiveStatusPlatform()
        }
    }

    // fork:perf:downloads-persist - the encode and the preferences write run off main. The latest snapshot
    // wins: a write that finds a newer snapshot queued skips itself, so the file always ends on the newest list.
    private val persistLock = SynchronizedObject()
    private val writeLock = SynchronizedObject()
    private var persistSequence = 0L
    private var writtenSequence = 0L
    private var pendingItems: List<DownloadItem>? = null

    private fun persist(writeThrough: Boolean = false) {
        val mySequence = synchronized(persistLock) {
            persistSequence += 1
            pendingItems = _uiState.value.items
            persistSequence
        }
        val write = {
            synchronized(writeLock) {
                val items = synchronized(persistLock) {
                    if (mySequence <= writtenSequence) return@synchronized null
                    writtenSequence = persistSequence
                    pendingItems.also { pendingItems = null }
                } ?: return@synchronized
                DownloadsStorage.savePayload(DownloadsCodec.encodePayload(items))
            }
        }
        // Write-through (enqueue, completion) runs here so a process kill cannot lose it; the rest runs off main.
        if (writeThrough) write() else scope.launch(Dispatchers.Default) { write() }
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    /** Records that lost the file of an unpacked archive, found while loading; relinked off the main thread afterwards. */
    private val relinkQueue = mutableListOf<DownloadItem>()

    /**
     * Records written by earlier versions after an unpack lost their link (the platform handed back the archive's
     * old transfer record, whose file was deleted). The video is still in the record's own folder, named after the
     * archive. One folder listing per folder; see [pickRelink] for what may be linked.
     */
    private fun relinkMissingVideos() {
        val queue = relinkQueue.toList()
        relinkQueue.clear()
        if (queue.isEmpty()) return
        val owner = loadedProfileId
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val items = _uiState.value.items
                val ownedUris = items.mapNotNullTo(HashSet()) { it.localFileUri }
                val ownedNames = items.mapTo(HashSet()) { it.fileName }
                val result = mutableListOf<Pair<DownloadItem, SiblingFile>>()
                queue.groupBy { it.localFileUri.orEmpty().replace("%2F", "/").substringBeforeLast('/') }.values.forEach { group ->
                    val siblings = ArchivePlatform.listSiblings(group.first().localFileUri ?: return@forEach) ?: return@forEach
                    group.forEach { item ->
                        val archiveName = ArchivePlatform.fileName(item.localFileUri.orEmpty()).ifBlank { item.fileName }
                        val match = pickRelink(archiveName, item.totalBytes, siblings, ownedUris, ownedNames)
                            ?: pickRelink(item.fileName, item.totalBytes, siblings, ownedUris, ownedNames)
                        if (match != null) {
                            ownedUris += match.uri
                            ownedNames += match.name
                            result += item to match
                        }
                    }
                }
                result
            }
            found.forEach { (item, match) ->
                mutateOwned(owner, item.id) { current ->
                    if (current.localFileUri == item.localFileUri) current.copy(localFileUri = match.uri, fileName = match.name) else current
                }
            }
        }
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return item.also { if (it.mayNeedRelink()) relinkQueue += it }
        return if (resolvedUri != item.localFileUri) {
            item.copy(localFileUri = resolvedUri)
        } else {
            item
        }
    }
}

/** A finished download and the URI that plays it. */
internal data class PlayableLocalDownload(val item: DownloadItem, val uri: String)

internal fun DownloadItem.hasPlayableLocalFile(): Boolean =
    status == DownloadStatus.Completed &&
        DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = localFileUri,
            destinationFileName = fileName,
        ) != null

@Serializable
internal data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
    val showMetadata: Map<String, StoredOfflineMeta> = emptyMap(),
)

@Serializable
private data class StoredDownloadItemsPayload(val items: List<DownloadItem> = emptyList())

/** A decoded downloads store plus how many stored items could not be read back. */
internal data class DecodedDownloads(
    val payload: StoredDownloadsPayload,
    /** Items that failed to decode; an unreadable store counts as one. */
    val droppedItems: Int,
)

internal object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun decodePayload(payload: String): StoredDownloadsPayload = decodeChecked(payload).payload

    fun decodeChecked(payload: String): DecodedDownloads {
        val parsed = try {
            json.parseToJsonElement(payload) as? kotlinx.serialization.json.JsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val root = parsed ?: return DecodedDownloads(StoredDownloadsPayload(), droppedItems = 1)
        var dropped = 0
        val items = (root["items"] as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { element ->
                runCatching { json.decodeFromJsonElement<DownloadItem>(element) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                    .also { if (it == null) dropped += 1 }
            }
        val metadata = runCatching {
            root["showMetadata"]?.let { json.decodeFromJsonElement<Map<String, StoredOfflineMeta>>(it) }.orEmpty()
        }.getOrDefault(emptyMap())
        return DecodedDownloads(StoredDownloadsPayload(items = items, showMetadata = metadata), dropped)
    }

    fun encodePayload(items: Collection<DownloadItem>): String =
        json.encodeToString(StoredDownloadItemsPayload(items = items.toList()))
}

private const val QUEUE_WATCHDOG_INTERVAL_MS = 15_000L
private const val PROGRESS_PERSIST_INTERVAL_MS = 5_000L
private const val SKIP_INTERVAL_SAVE_TIMEOUT_MS = 15_000L

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                normalizedKey.equals("Accept-Encoding", ignoreCase = true) ||
                normalizedKey.equals("Range", ignoreCase = true)
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

internal fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

private fun buildFileName(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    fallbackTitle: String,
    sourceUrl: String,
    sourceFileName: String?,
    downloadId: String,
): String {
    val baseTitle = if (seasonNumber != null && episodeNumber != null) {
        buildString {
            append(title)
            append(" S")
            append(seasonNumber.toString().padStart(2, '0'))
            append('E')
            append(episodeNumber.toString().padStart(2, '0'))
            if (!episodeTitle.isNullOrBlank()) {
                append(' ')
                append(episodeTitle)
            }
        }
    } else {
        title.ifBlank { fallbackTitle }
    }

    val extension = sourceUrl.fileExtensionFromUrl()
        ?: sourceFileName?.fileExtensionFromUrl()
        ?: "mp4"
    return buildString {
        append(baseTitle.sanitizeFileName().ifBlank { "download" }.take(92))
        append('_')
        append(downloadId)
        append('.')
        append(extension)
    }
}

/** The name a bare-link download shows: [fileName], else the last part of the link. */
internal fun urlDownloadShownName(sourceUrl: String, fileName: String?): String =
    fileName?.trim()?.takeIf { it.isNotEmpty() }
        ?: sourceUrl.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').ifBlank { "download" }

/** The record for a bare-link download (see [DownloadsRepository.enqueueFromUrl]); pure so a test can run it. */
internal fun buildUrlDownloadItem(
    downloadId: String,
    sourceUrl: String,
    headers: Map<String, String>,
    fileName: String?,
    now: Long,
    artwork: UrlDownloadArtwork? = null, // fork:poster:artwork
): DownloadItem {
    val shownName = urlDownloadShownName(sourceUrl, fileName) // fork:resume:attach
    val title = shownName.substringBeforeLast('.', shownName).ifBlank { shownName }
    return DownloadItem(
        id = downloadId,
        contentType = "movie",
        parentMetaId = "browser:$downloadId",
        parentMetaType = "movie",
        videoId = "browser:$downloadId",
        title = title,
        streamTitle = shownName,
        providerName = "Browser",
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizeRequestHeaders(headers),
        fileName = buildFileName(
            title = title,
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            fallbackTitle = shownName,
            sourceUrl = shownName,
            sourceFileName = sourceUrl,
            downloadId = downloadId,
        ),
        status = DownloadStatus.Queued,
        createdAtEpochMs = now,
        updatedAtEpochMs = now,
    ).withUrlArtwork(artwork) // fork:poster:artwork
}

private fun String.sanitizeFileName(): String =
    trim().replace(Regex("[^A-Za-z0-9._ -]"), "_")

private fun String.fileExtensionFromUrl(): String? {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()

    return suffix.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}

internal fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}

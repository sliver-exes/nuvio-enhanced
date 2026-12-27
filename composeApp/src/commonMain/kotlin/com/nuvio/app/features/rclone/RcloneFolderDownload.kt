package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsStoragePlatform
import com.nuvio.app.features.downloads.isDownloadNetworkAllowed
import com.nuvio.app.isIos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.rclone_download_all
import nuvio.composeapp.generated.resources.rclone_download_folder
import nuvio.composeapp.generated.resources.rclone_download_season
import nuvio.composeapp.generated.resources.rclone_folder_download_capped
import nuvio.composeapp.generated.resources.rclone_folder_download_confirm
import nuvio.composeapp.generated.resources.rclone_folder_download_done
import nuvio.composeapp.generated.resources.rclone_folder_download_empty
import nuvio.composeapp.generated.resources.rclone_folder_download_failed
import nuvio.composeapp.generated.resources.rclone_folder_download_ios
import nuvio.composeapp.generated.resources.rclone_folder_download_large
import nuvio.composeapp.generated.resources.rclone_folder_download_partial
import nuvio.composeapp.generated.resources.rclone_folder_download_skipped
import nuvio.composeapp.generated.resources.rclone_folder_download_space
import nuvio.composeapp.generated.resources.rclone_folder_download_summary
import nuvio.composeapp.generated.resources.rclone_folder_download_wifi
import nuvio.composeapp.generated.resources.rclone_folder_filter_sub
import nuvio.composeapp.generated.resources.rclone_series_download_unindexed
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * One folder's contents for the actions that walk folders (Play all, Shuffle): the index, or, for a remote whose
 * index has not listed the folder (the same test the folder view uses, [RcloneLiveLogic.useLive]), the live listing. A failed
 * live call falls back to what the index has.
 */
internal object RcloneFolderSource {
    suspend fun children(remote: String, folder: String): IndexChildren = resolve(
        listed = RcloneIndexing.folderListed(remote, folder),
        live = {
            val live = RcloneLibrary.listLive(remote, folder) as? RcloneListState.Ready
            live?.let {
                val view = RcloneLiveLogic.view(remote, folder, it.folder, RcloneBrowsePrefs.excluded(remote))
                IndexChildren(view.folders, view.videos)
            }
        },
        index = { RcloneIndexing.children(remote, folder) },
    )

    /** Index first; the live listing only when the index has not listed the folder, and the index again if live fails. Unit-tested. */
    suspend fun resolve(
        listed: Boolean,
        live: suspend () -> IndexChildren?,
        index: suspend () -> IndexChildren,
    ): IndexChildren {
        if (RcloneLiveLogic.useLive(listed)) live()?.let { return it }
        return index()
    }
}

/** "Download all" / "Download season N" of a series' title page: which cloud episodes to queue. */
internal data class SeriesDownloadRequest(val title: String, val metaId: String?, val season: Int?)

/** The pure part of the series download: one file per episode from the index candidates, in order. Unit-tested. */
internal object RcloneSeriesDownloadLogic {
    private fun resolution(badges: String): Int = when {
        "2160p" in badges -> 4
        "1080p" in badges -> 3
        "720p" in badges -> 2
        "576p" in badges || "480p" in badges -> 1
        else -> 0
    }

    /**
     * From the candidates the index returned for a title, the episodes to queue: only files that parse as an episode,
     * whose parsed title is one of [titleKeys] (a file matched to the series by id is taken whatever its name says),
     * of [season] when one is asked. A season-less file counts as season 1. One file per episode: the best resolution,
     * then the bigger one. Episodes downloaded or queued already ([blockedVideoIds]) are left out.
     */
    fun select(
        candidates: List<IndexHit>,
        titleKeys: Set<String>,
        metaId: String?,
        season: Int?,
        blockedVideoIds: Set<String>,
        partial: Boolean = false,
    ): FolderDownloadPlan {
        val episodes = candidates
            .distinctBy { it.remote to it.path }
            .filter { hit ->
                val episode = hit.episode ?: return@filter false
                episode >= 0 &&
                    (season == null || (hit.season ?: 1) == season) &&
                    ((metaId != null && hit.matchId == metaId) || RcloneNameParser.normalizeTitle(hit.title.orEmpty()) in titleKeys)
            }
        val best = episodes
            .groupBy { (it.season ?: 1) to it.episode!! }
            .map { (_, files) ->
                files.sortedWith(compareByDescending<IndexHit> { resolution(it.badges) }.thenByDescending { it.size }.thenBy { it.path }).first()
            }
        val (blocked, open) = best.partition { RclonePaths.videoId(it.remote, it.path) in blockedVideoIds }
        val ordered = open.sortedWith(compareBy<IndexHit> { it.season ?: 1 }.thenBy { it.episode }.thenBy { it.path })
        return FolderDownloadPlan(
            files = ordered,
            totalBytes = ordered.sumOf { it.size.coerceAtLeast(0L) },
            unknownSizes = ordered.count { it.size < 0 },
            skipped = blocked.size,
            partial = partial,
        )
    }

    /** True when a remote in [remotes] has no finished index run or still has folders unlisted: a title search over the index can miss its files. */
    fun indexIncomplete(status: Map<String, IndexStatus>, remotes: Collection<String>): Boolean =
        remotes.any { r -> status[r].let { it == null || it.lastCompleteMs == 0L || it.leftFolders > 0 } }
}

/** What "Download folder" would queue, worked out before anything is. */
internal class FolderDownloadPlan(
    /** The videos to queue, in natural order (Season 1 before Season 2 before Season 10, S01E01 first). */
    val files: List<IndexHit>,
    /** Sum of the known sizes; files whose size is unknown count 0 here and in [unknownSizes]. */
    val totalBytes: Long,
    val unknownSizes: Int,
    /** Files left out because they are downloaded already or waiting in the queue. */
    val skipped: Int,
    /** The walk hit the folder or video cap (or the index of a remote is incomplete): the list may be missing files. */
    val partial: Boolean = false,
) {
    val count: Int get() = files.size

    /** Past this the sheet warns before queueing. */
    val large: Boolean get() = count > RcloneFolderDownloadLogic.LARGE_FOLDER
}

/** The pure part: which files a folder download takes. Unit-tested. */
internal object RcloneFolderDownloadLogic {
    const val LARGE_FOLDER = 500

    /**
     * From [candidates] (videos of one remote found in or under [folder]) the files to queue. With
     * [includeSubfolders] false only the videos right in [folder] count. Files whose download id is in
     * [blockedVideoIds] (downloaded or queued already) are skipped, not counted in the size.
     */
    fun select(
        candidates: List<IndexHit>,
        folder: String,
        includeSubfolders: Boolean,
        blockedVideoIds: Set<String>,
        partial: Boolean = false,
    ): FolderDownloadPlan {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val inScope = candidates
            .distinctBy { it.remote to it.path }
            .filter { hit ->
                hit.path.startsWith(prefix) &&
                    (includeSubfolders || RclonePaths.parent(hit.path) == folder)
            }
        val (blocked, open) = inScope.partition { RclonePaths.videoId(it.remote, it.path) in blockedVideoIds }
        val ordered = open.sortedWith(compareBy<IndexHit> { RcloneSortKey.of(it.path) }.thenBy { it.path })
        return FolderDownloadPlan(
            files = ordered,
            totalBytes = ordered.sumOf { it.size.coerceAtLeast(0L) },
            unknownSizes = ordered.count { it.size < 0 },
            skipped = blocked.size,
            partial = partial,
        )
    }

    /** True when the files need more room than the device has. An unknown total never blocks. */
    fun spaceShort(totalBytes: Long, freeBytes: Long): Boolean = totalBytes > 0 && freeBytes >= 0 && totalBytes > freeBytes
}

internal data class FolderDownloadUi(
    val remote: String,
    val folder: String,
    val includeSubfolders: Boolean = true,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val plan: FolderDownloadPlan? = null,
    /** Set when the confirm found the files do not fit: (needed, free) bytes. */
    val noSpace: Pair<Long, Long>? = null,
    val networkWaits: Boolean = false,
    /** Set for a series' title page: the sheet is "Download all" over the index's episodes, not a folder. */
    val series: SeriesDownloadRequest? = null,
    /** Set by [RcloneFolderDownloads.openSelected]: exactly these files, no folder walk. */
    val selected: List<IndexHit>? = null,
)

/**
 * "Download folder": lists the videos of a folder (the index by path prefix when the remote has one, else one recursive
 * operations/list, started by the user and under the tpslimit), shows the count and size, and queues each file through
 * the same per-file path as the single download ([RcloneDownloads.enqueue]): the downloader's queue, its free-space
 * and network rules, subtitles beside each video, and series grouping from the file-name parser.
 */
internal object RcloneFolderDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<FolderDownloadUi?>(null)
    val state: StateFlow<FolderDownloadUi?> = _state.asStateFlow()
    private var planJob: Job? = null

    /** Opens the sheet for [folder] of [remote] and starts listing it. */
    fun open(remote: String, folder: String) {
        _state.value = FolderDownloadUi(remote, folder)
        plan()
    }

    /** Opens the same sheet for the cloud episodes of a series (all seasons, or [SeriesDownloadRequest.season]). */
    fun openSeries(request: SeriesDownloadRequest) {
        _state.value = FolderDownloadUi(remote = "", folder = "", series = request)
        plan()
    }

    /**
     * Opens the same sheet for exactly [files] (the ones the user ticked in a folder; they can span several folders of
     * [remote]). No listing happens: the count and size are those of the files.
     */
    fun openSelected(remote: String, files: List<IndexHit>) {
        _state.value = FolderDownloadUi(remote = remote, folder = "", selected = files)
        plan()
    }

    fun setIncludeSubfolders(on: Boolean) {
        _state.update { it?.copy(includeSubfolders = on, loading = true, failed = false, plan = null, noSpace = null) }
        plan()
    }

    fun dismiss() {
        planJob?.cancel()
        _state.value = null
    }

    private fun plan() {
        planJob?.cancel()
        val start = _state.value ?: return
        planJob = scope.launch {
            val result = try {
                val series = start.series
                val selected = start.selected
                if (selected != null) {
                    RcloneSelectedDownloadLogic.select(selected, blockedIds())
                } else if (series != null) {
                    val keys = RcloneStreamMatcher.titleKeys(series.title)
                    val remotes = RcloneLibrary.activeRemotes.value
                    val (byId, byTitle) = RcloneIndexing.candidatesFor(keys, series.metaId, remotes, SERIES_CANDIDATES)
                    val incomplete = RcloneSeriesDownloadLogic.indexIncomplete(RcloneIndexing.state.value.status, remotes)
                    RcloneSeriesDownloadLogic.select(byId + byTitle, keys, series.metaId, series.season, blockedIds(), incomplete)
                } else {
                    val found = candidates(start.remote, start.folder, start.includeSubfolders)
                    if (found == null) null else {
                        RcloneFolderDownloadLogic.select(found.hits, start.folder, start.includeSubfolders, blockedIds(), found.truncated)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _state.update {
                if (it?.remote == start.remote && it.folder == start.folder && it.includeSubfolders == start.includeSubfolders && it.series == start.series && it.selected == start.selected) {
                    it.copy(loading = false, failed = result == null, plan = result, networkWaits = !isDownloadNetworkAllowed())
                } else {
                    it
                }
            }
        }
    }

    private fun blockedIds(): Set<String> {
        DownloadsRepository.ensureLoaded()
        return DownloadsRepository.uiState.value.items
            .filter { it.status != DownloadStatus.Failed }
            .map { it.videoId }
            .toSet()
    }

    /**
     * The videos in or under [folder]: index first, a live listing for every folder the index has not listed (the
     * top folder as one recursive call), and a flag when the folder cap cut the walk short.
     */
    private suspend fun candidates(remote: String, folder: String, includeSubfolders: Boolean): RclonePlaylists.Collected? {
        if (RcloneLiveLogic.useLive(RcloneIndexing.folderListed(remote, folder))) {
            val all = RcloneLibrary.listForDownload(remote, folder, includeSubfolders) ?: return null
            return RclonePlaylists.Collected(all, false)
        }
        if (!includeSubfolders) {
            return RclonePlaylists.Collected(RcloneFolderSource.children(remote, folder).videos, false)
        }
        return RclonePlaylists.collectCapped(folder, INDEX_LIMIT) { RcloneFolderSource.children(remote, it) }
    }

    /** Checks the space, then queues every file in order and says how it went. */
    fun confirm() {
        val ui = _state.value ?: return
        val plan = ui.plan ?: return
        if (plan.count == 0) return
        val free = runCatching { DownloadsStoragePlatform.getDeviceStorageStats().freeBytes }.getOrDefault(-1L)
        if (RcloneFolderDownloadLogic.spaceShort(plan.totalBytes, free)) {
            _state.update { it?.copy(noSpace = plan.totalBytes to free) }
            return
        }
        _state.value = null
        scope.launch {
            var queued = 0
            var failed = 0
            for (hit in plan.files) {
                val ok = try {
                    RcloneDownloads.enqueue(hit)?.isSuccess == true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (ok) queued++ else failed++
            }
            val done = getString(Res.string.rclone_folder_download_done, queued)
            NuvioToastController.show(if (failed == 0) done else done + " · " + getString(Res.string.rclone_folder_download_partial, failed))
        }
    }

    private const val INDEX_LIMIT = 20_000
    private const val SERIES_CANDIDATES = 3000
}

/** Hosts the confirm sheet of [RcloneFolderDownloads]; one per screen that offers "Download folder". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RcloneFolderDownloadHost(forSeries: Boolean = false) {
    val ui by RcloneFolderDownloads.state.collectAsStateWithLifecycle()
    val current = ui ?: return
    // Discover and a title page can be composed together: each hosts only its own kind of request.
    if ((current.series != null) != forSeries) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    NuvioModalBottomSheet(
        onDismissRequest = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = RcloneFolderDownloads::dismiss) } },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = nuvioSafeBottomPadding(16.dp)),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = when {
                    current.series?.season != null -> stringResource(Res.string.rclone_download_season, current.series.season)
                    current.series != null -> stringResource(Res.string.rclone_download_all)
                    else -> stringResource(Res.string.rclone_download_folder)
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = current.series?.title ?: RclonePaths.name(current.folder).ifEmpty { current.remote },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (current.series == null && current.selected == null) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { RcloneFolderDownloads.setIncludeSubfolders(!current.includeSubfolders) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = current.includeSubfolders, onCheckedChange = RcloneFolderDownloads::setIncludeSubfolders)
                    Text(text = stringResource(Res.string.rclone_folder_filter_sub), style = MaterialTheme.typography.bodyMedium)
                }
            }
            val plan = current.plan
            when {
                current.loading -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                current.failed || plan == null -> Text(stringResource(Res.string.rclone_folder_download_failed), color = MaterialTheme.colorScheme.error)
                plan.count == 0 -> Text(stringResource(Res.string.rclone_folder_download_empty))
                else -> Text(
                    text = stringResource(Res.string.rclone_folder_download_summary, plan.count, formatRcloneSize(plan.totalBytes).ifEmpty { "0 B" }),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (plan != null && plan.skipped > 0) Note(stringResource(Res.string.rclone_folder_download_skipped, plan.skipped))
            if (plan != null && plan.partial) Note(stringResource(if (current.series != null) Res.string.rclone_series_download_unindexed else Res.string.rclone_folder_download_capped))
            if (plan != null && plan.large) Note(stringResource(Res.string.rclone_folder_download_large, plan.count))
            current.noSpace?.let { (need, free) ->
                Text(
                    text = stringResource(Res.string.rclone_folder_download_space, formatRcloneSize(need), formatRcloneSize(free)),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (current.networkWaits) Note(stringResource(Res.string.rclone_folder_download_wifi))
            if (isIos) Note(stringResource(Res.string.rclone_folder_download_ios))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = RcloneFolderDownloads::dismiss) { Text(stringResource(Res.string.action_cancel)) }
                TextButton(onClick = RcloneFolderDownloads::confirm, enabled = plan != null && plan.count > 0 && !current.loading) {
                    Text(stringResource(Res.string.rclone_folder_download_confirm, plan?.count ?: 0))
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text = text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

package com.nuvio.app.features.rclone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.rclone_download_action
import nuvio.composeapp.generated.resources.rclone_discover_empty
import nuvio.composeapp.generated.resources.rclone_discover_empty_hidden
import nuvio.composeapp.generated.resources.rclone_live_failed
import nuvio.composeapp.generated.resources.rclone_live_saved_hint
import nuvio.composeapp.generated.resources.rclone_live_timeout
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.rclone_download_folder
import nuvio.composeapp.generated.resources.rclone_excluded_count
import nuvio.composeapp.generated.resources.rclone_folder_filter_action
import nuvio.composeapp.generated.resources.rclone_folder_filter_count
import nuvio.composeapp.generated.resources.rclone_folder_filter_hint
import nuvio.composeapp.generated.resources.rclone_folder_filter_none
import nuvio.composeapp.generated.resources.rclone_excluded_title
import nuvio.composeapp.generated.resources.rclone_hint_anime
import nuvio.composeapp.generated.resources.rclone_hint_movies
import nuvio.composeapp.generated.resources.rclone_hint_other
import nuvio.composeapp.generated.resources.rclone_hint_series
import nuvio.composeapp.generated.resources.rclone_menu_clear_hint
import nuvio.composeapp.generated.resources.rclone_menu_exclude
import nuvio.composeapp.generated.resources.rclone_menu_mark_as
import nuvio.composeapp.generated.resources.rclone_menu_play_all
import nuvio.composeapp.generated.resources.rclone_menu_shuffle
import nuvio.composeapp.generated.resources.rclone_restore
import nuvio.composeapp.generated.resources.rclone_series_summary
import nuvio.composeapp.generated.resources.rclone_titles_summary
import nuvio.composeapp.generated.resources.rclone_view_folders
import nuvio.composeapp.generated.resources.rclone_view_titles
import nuvio.composeapp.generated.resources.rclone_connect_button
import nuvio.composeapp.generated.resources.rclone_discover_no_remotes
import nuvio.composeapp.generated.resources.rclone_discover_no_results
import nuvio.composeapp.generated.resources.rclone_discover_root
import nuvio.composeapp.generated.resources.rclone_downloaded_copy
import nuvio.composeapp.generated.resources.rclone_episode_count
import nuvio.composeapp.generated.resources.rclone_folder_count
import nuvio.composeapp.generated.resources.rclone_movie_count
import nuvio.composeapp.generated.resources.rclone_season_count
import nuvio.composeapp.generated.resources.rclone_video_count
import nuvio.composeapp.generated.resources.rclone_view_grid
import nuvio.composeapp.generated.resources.rclone_view_list
import nuvio.composeapp.generated.resources.rclone_unavailable_offline
import nuvio.composeapp.generated.resources.cloudc_add_to_library
import nuvio.composeapp.generated.resources.cloudc_mark_unwatched
import nuvio.composeapp.generated.resources.cloudc_mark_watched
import nuvio.composeapp.generated.resources.cloudc_search_incomplete
import nuvio.composeapp.generated.resources.cloudc_search_min_chars
import nuvio.composeapp.generated.resources.cloudc_select
import nuvio.composeapp.generated.resources.cloudc_select_all
import nuvio.composeapp.generated.resources.cloudc_selected_count
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal class RcloneDiscoverActions(
    val onGoTo: (path: String) -> Unit,
    val onEnter: (folder: String) -> Unit,
    val onUp: () -> Unit,
    /** A video was tapped: its title page opens, and that is where its metadata is looked up. */
    val onVideo: (MetaPreview) -> Unit,
    /** The download icon of a video row: the file and its subtitles go to Downloaded. */
    val onDownload: (IndexHit) -> Unit = RcloneDownloads::enqueueWithToast,
    val onTitles: (Boolean) -> Unit = {},
    val onChip: (FilterChip) -> Unit = {},
    val onExclude: (remote: String, path: String, on: Boolean) -> Unit = { _, _, _ -> },
    val onHint: (remote: String, path: String, hint: FolderHint?) -> Unit = { _, _, _ -> },
    /** A series group or a folder queue: its title page lists the files and plays them in order. */
    val onPlaylist: (MetaPreview) -> Unit = {},
    /** The list reached its end and the folder has more pages in the index. */
    val onMore: () -> Unit = {},
    /** Retry of a live folder listing that failed. */
    val onRetry: () -> Unit = {},
    /** The empty state without remotes: opens Connected Services, where the rclone sheet is. Null hides the button. */
    val onConnect: (() -> Unit)? = null,
    /** The filter icon of the chip row, the text of the box and the "Include subfolders" switch. */
    /** "Download folder" of a folder's menu and of the open folder's header: opens the confirm sheet. */
    val onDownloadFolder: (remote: String, folder: String) -> Unit = RcloneFolderDownloads::open,
    val onFilterOpen: (Boolean) -> Unit = RcloneDiscover::setFilterOpen,
    val onFilter: (String) -> Unit = RcloneDiscover::setFilter,
    /** A row was ticked or unticked (key from [CloudSelect]); a tap on a row does this while selecting. */
    val onToggleSelect: (key: String) -> Unit = RcloneDiscover::toggleSelect,
    val onClearSelection: () -> Unit = RcloneDiscover::clearSelection,
    val onSelectAll: () -> Unit = RcloneDiscover::selectAll,
    /** Download of the selection bar: only the ticked files, through the confirm sheet. */
    val onDownloadSelected: () -> Unit = RcloneDiscover::downloadSelected,
    val onMarkSelected: (watched: Boolean) -> Unit = RcloneDiscover::markSelected,
    val onAddSelectedToLibrary: () -> Unit = RcloneDiscover::addSelectedToLibrary,
    /** A folder row came on screen: resolves whether it is a series folder (one Series card). */
    val onFolderCard: suspend (remote: String, folder: String) -> Unit = RcloneDiscover::requestFolderCard,
    /**
     * The long-press card menu of a row: Part B's RcloneCardMenu (library, watched, download) and then [extraItems]
     * (Select, Play all, Shuffle, Mark as type, Exclude). It is the only folder menu; the screen supplies it.
     */
    val cardMenu: @Composable (card: CloudCard, extraItems: List<CloudMenuExtra>, onDismiss: () -> Unit) -> Unit = { _, _, _ -> },
)

/** One more item of the long-press menu, as data: the integration renders it in the menu it hosts. */
internal class CloudMenuExtra(
    val label: String,
    val icon: ImageVector? = null,
    /** Shown ticked (the folder's current type mark). */
    val selected: Boolean = false,
    /** Runs after the menu is dismissed. */
    val onClick: () -> Unit,
)

/** The content under Discover's filter row while Type is Cloud: a search result list, or the folder view. */
internal fun LazyListScope.rcloneDiscoverContent(
    state: RcloneDiscoverState,
    /** The index state per remote, only to know which remotes have an index: nothing about indexing is shown here. */
    indexRuns: Map<String, IndexRunState>,
    actions: RcloneDiscoverActions,
    /** Kept for callers: the columns of the poster grid come from [grid]. */
    gridColumns: Int = 2,
    /** The poster grid ([rememberCloudGridModel]) every view of Discover > Cloud draws its cards in. */
    grid: CloudGridModel? = null,
) {
    if (state.activeRemotes.isEmpty()) {
        item(key = "cloud-none") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_discover_root),
                message = stringResource(Res.string.rclone_discover_no_remotes),
                actionLabel = actions.onConnect?.let { stringResource(Res.string.rclone_connect_button) },
                onActionClick = actions.onConnect,
            )
        }
        return
    }
    // The Titles view is read from the index, so a remote without one has none: the chip is hidden and the browser shows
    // the live folder listing only (index progress lives in the rclone config section).
    val scopeRemotes = state.scope?.let { listOf(it) } ?: state.activeRemotes
    val titlesOffered = RcloneTitlesAvailability.offered(scopeRemotes, indexRuns)
    val titlesMode = cloudTitlesMode(state, indexRuns)
    item(key = "cloud-modes") { ModeBar(if (titlesMode == state.titlesMode) state else state.copy(titlesMode = titlesMode), scopeRemotes, titlesOffered, actions) }
    if (state.searching) {
        searchRows(state, grid)
        return
    }
    if (state.selecting) {
        stickyHeader(key = "cloud-select-bar") { SelectionBar(state, actions) }
    }
    if (titlesMode) {
        titleRows(state.titles, grid)
        return
    }
    item(key = "cloud-path") { PathBar(state, actions) }
    val view = state.shown
    when {
        state.loading && view.folders.isEmpty() && view.videos.isEmpty() -> item(key = "cloud-loading") {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }

        state.liveError != null -> item(key = "cloud-live-error") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(
                    if (state.liveError.timedOut) Res.string.rclone_live_timeout else Res.string.rclone_live_failed,
                ),
                message = "",
                actionLabel = stringResource(Res.string.action_retry),
                onActionClick = actions.onRetry,
            )
        }

        view.folders.isEmpty() && view.videos.isEmpty() && state.filterText.isNotBlank() -> item(key = "cloud-filter-none") {
            if (!state.filtering) {
                HomeEmptyStateCard(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    title = stringResource(Res.string.rclone_folder_filter_none),
                    message = "",
                )
            }
        }

        view.folders.isEmpty() && view.videos.isEmpty() -> item(key = "cloud-empty") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_discover_empty),
                message = if (view.hiddenExcluded > 0) stringResource(Res.string.rclone_discover_empty_hidden, view.hiddenExcluded) else "",
            )
        }

        else -> {
            // Only the "could not reach, showing the saved index" notice stays; "not indexed yet" is index status.
            view.savedFrom?.let { remote ->
                item(key = "cloud-live-hint") { LiveHint(remote) }
            }
            item(key = "cloud-summary") {
                Text(
                    text = listOfNotNull(
                        pluralStringResource(Res.plurals.rclone_folder_count, view.folders.size, view.folders.size).takeIf { view.folders.isNotEmpty() },
                        view.videos.count { !RcloneArchiveRows.isArchive(it.name) }.let { videoCount ->
                            pluralStringResource(Res.plurals.rclone_video_count, videoCount, videoCount).takeIf { videoCount > 0 }
                        },
                    ).joinToString(" · "),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Folders first, then the videos, all as poster cards (a remote is a folder card too).
            grid?.let { cloudPosterGrid(it) }
            if (view.hasMore) {
                item(key = "cloud-more") {
                    // Composed only once the list has scrolled to its end; the key restarts the effect after each page.
                    LaunchedEffect(view.folders.size + view.videos.size) { actions.onMore() }
                    Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.searchRows(state: RcloneDiscoverState, grid: CloudGridModel?) {
    if (!RcloneCloudSearch.isRunnable(state.query)) {
        item(key = "cloud-search-short") {
            Text(
                text = stringResource(Res.string.cloudc_search_min_chars, RcloneCloudSearch.MIN_QUERY_LENGTH),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    if (state.searchBusy) {
        item(key = "cloud-search-busy") {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
    if (state.searchIncomplete) {
        item(key = "cloud-search-incomplete") {
            Text(
                text = stringResource(Res.string.cloudc_search_incomplete),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (state.searchCards.isEmpty()) {
        if (!state.searchBusy) {
            item(key = "cloud-search-empty") {
                Text(
                    text = stringResource(Res.string.rclone_discover_no_results),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    grid?.let { cloudPosterGrid(it) }
}

internal fun CloudCard.toPreview(): MetaPreview = MetaPreview(id = id, type = pageType ?: "series", name = title)

/**
 * The items the long-press menu gets as data: Select (a folder or file row of the open folder), and for a folder the
 * folder items of the old three-dot menu (Play all, Shuffle, Mark as type, Exclude).
 */
@Composable
internal fun rowExtras(
    dismiss: () -> Unit,
    selectKey: String?,
    remote: String?,
    folder: String?,
    hint: FolderHint?,
    actions: RcloneDiscoverActions,
    /** A single file card: its menu offers Download (in every view, not only while selecting). */
    download: IndexHit? = null,
): List<CloudMenuExtra> {
    val select = stringResource(Res.string.cloudc_select)
    val playAll = stringResource(Res.string.rclone_menu_play_all)
    val shuffle = stringResource(Res.string.rclone_menu_shuffle)
    val clear = stringResource(Res.string.rclone_menu_clear_hint)
    val exclude = stringResource(Res.string.rclone_menu_exclude)
    val marks = FolderHint.values().map { it to stringResource(Res.string.rclone_menu_mark_as, hintLabel(it)) }
    val downloadLabel = stringResource(Res.string.rclone_download_action)
    val items = ArrayList<CloudMenuExtra>()
    if (download != null) {
        items += CloudMenuExtra(downloadLabel, Icons.Rounded.Download) { dismiss(); actions.onDownload(download) }
    }
    if (selectKey != null) {
        items += CloudMenuExtra(select, Icons.Rounded.Checklist) { dismiss(); actions.onToggleSelect(selectKey) }
    }
    if (remote != null && folder != null) {
        val name = RclonePaths.name(folder)
        items += CloudMenuExtra(playAll, Icons.Rounded.PlayArrow) {
            dismiss()
            actions.onPlaylist(MetaPreview(id = RclonePlaylistRefs.folderRef(remote, folder, null).encode(), type = "series", name = name))
        }
        items += CloudMenuExtra(shuffle) {
            dismiss()
            val seed = kotlin.random.Random.nextLong()
            actions.onPlaylist(MetaPreview(id = RclonePlaylistRefs.folderRef(remote, folder, seed).encode(), type = "series", name = name))
        }
        for ((kind, label) in marks) {
            items += CloudMenuExtra(label, selected = hint == kind) { dismiss(); actions.onHint(remote, folder, kind) }
        }
        if (hint != null) items += CloudMenuExtra(clear) { dismiss(); actions.onHint(remote, folder, null) }
        items += CloudMenuExtra(exclude) { dismiss(); actions.onExclude(remote, folder, true) }
    }
    return items
}

/** "N selected" with Close, Select all, Download (the ticked files only), Mark watched / unwatched and Add to library. */
@Composable
private fun SelectionBar(state: RcloneDiscoverState, actions: RcloneDiscoverActions) {
    val hasFiles = CloudSelect.files(state).isNotEmpty()
    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = actions.onClearSelection, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(Res.string.action_close), modifier = Modifier.size(20.dp))
            }
            Text(
                text = stringResource(Res.string.cloudc_selected_count, state.selection.size),
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SelectionAction(Icons.Rounded.SelectAll, stringResource(Res.string.cloudc_select_all), true, actions.onSelectAll)
            SelectionAction(Icons.Rounded.Download, stringResource(Res.string.rclone_download_action), hasFiles, actions.onDownloadSelected)
            SelectionAction(Icons.Rounded.Visibility, stringResource(Res.string.cloudc_mark_watched), true) { actions.onMarkSelected(true) }
            SelectionAction(Icons.Rounded.VisibilityOff, stringResource(Res.string.cloudc_mark_unwatched), true) { actions.onMarkSelected(false) }
            SelectionAction(Icons.Rounded.VideoLibrary, stringResource(Res.string.cloudc_add_to_library), true, actions.onAddSelectedToLibrary)
        }
    }
}

@Composable
private fun SelectionAction(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp)) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(20.dp))
    }
}

/** "2160p · HDR · HEVC · 12.1 GB": what the file name and size say. */
internal fun hitSubtitle(hit: IndexHit): String? =
    listOfNotNull(hit.badges.trim().ifEmpty { null }, formatRcloneSize(hit.size).ifEmpty { null })
        .joinToString(" · ")
        .ifEmpty { null }

/** "Could not reach <remote> · showing the saved index". */
@Composable
private fun LiveHint(remote: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(Res.string.rclone_live_saved_hint, remote),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PathBar(state: RcloneDiscoverState, actions: RcloneDiscoverActions) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Crumb(state.scope ?: stringResource(Res.string.rclone_discover_root)) { actions.onGoTo("") }
            val parts = state.path.split('/').filter { it.isNotEmpty() }
            parts.forEachIndexed { position, part ->
                // A folder merged into its same-named parent shows as one crumb (the parent's).
                if (parts.take(position + 1).joinToString("/") in state.merged) return@forEachIndexed
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val target = parts.take(position + 1).joinToString("/")
                Crumb(part) { actions.onGoTo(target) }
            }
        }
        // The open folder's own download: not on the remote list, and not on a folder listed live that failed.
        val here = RcloneDiscover.resolve(state.scope, state.path)
        if (here != null) {
            IconButton(onClick = { actions.onDownloadFolder(here.first, here.second) }, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = stringResource(Res.string.rclone_download_folder),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Crumb(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** Tiles per row of the folder grid: two on a phone, more as the width allows (a tile wants about 156 dp). */
internal fun rcloneGridColumns(widthDp: Float): Int = ((widthDp - 24f) / 156f).toInt().coerceIn(2, 8)

@Composable
private fun hintLabel(hint: FolderHint): String = stringResource(
    when (hint) {
        FolderHint.Movies -> Res.string.rclone_hint_movies
        FolderHint.Series -> Res.string.rclone_hint_series
        FolderHint.Anime -> Res.string.rclone_hint_anime
        FolderHint.Other -> Res.string.rclone_hint_other
    },
)

@Composable
private fun ChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** The "Filter this folder" field with its clear button, the "N of M" count and, for indexed folders, Include subfolders. */
@Composable
private fun FolderFilterBox(state: RcloneDiscoverState, actions: RcloneDiscoverActions) {
    // The text is held here so typing is never behind the state flow; the library gets every change.
    var text by remember { mutableStateOf(state.filterText) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; actions.onFilter(it) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(Res.string.rclone_folder_filter_hint)) },
            trailingIcon = {
                IconButton(onClick = { if (text.isEmpty()) actions.onFilterOpen(false) else { text = ""; actions.onFilter("") } }) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(Res.string.compose_search_clear), modifier = Modifier.size(18.dp))
                }
            },
        )
        val counts = state.filterCounts
        if (counts != null && state.filterText.isNotBlank()) {
            Text(
                text = stringResource(Res.string.rclone_folder_filter_count, counts.first, counts.second),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Folders / Titles, and the excluded folders of what is on screen (a list to restore them from). */
@Composable
private fun ModeBar(state: RcloneDiscoverState, scopeRemotes: List<String>, titlesOffered: Boolean, actions: RcloneDiscoverActions) {
    var showExcluded by remember { mutableStateOf(false) }
    val excluded = scopeRemotes.flatMap { remote -> state.prefs.excluded(remote).map { remote to it } }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChipPill(stringResource(Res.string.rclone_view_folders), selected = !state.titlesMode) { actions.onTitles(false) }
        if (titlesOffered) ChipPill(stringResource(Res.string.rclone_view_titles), selected = state.titlesMode) { actions.onTitles(true) }
        if (!state.titlesMode && !state.searching) {
            IconButton(onClick = { actions.onFilterOpen(!state.filterOpen) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(Res.string.rclone_folder_filter_action),
                    modifier = Modifier.size(20.dp),
                    tint = if (state.filterOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (excluded.isNotEmpty()) {
            ChipPill(stringResource(Res.string.rclone_excluded_count, excluded.size), selected = false) { showExcluded = true }
        }
    }
    if (state.filterOpen && !state.titlesMode && !state.searching) FolderFilterBox(state, actions)
    if (showExcluded && excluded.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showExcluded = false },
            title = { Text(stringResource(Res.string.rclone_excluded_title)) },
            text = {
                Column {
                    excluded.forEach { (remote, path) ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "$remote:$path",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(onClick = { actions.onExclude(remote, path, false) }) {
                                Text(stringResource(Res.string.rclone_restore))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showExcluded = false }) { Text(stringResource(Res.string.action_done)) } },
        )
    }
}

/** Series first (grouped by season on their page), then movies, as poster cards. */
private fun LazyListScope.titleRows(titles: TitlesView, grid: CloudGridModel?) {
    if (titles.series.isEmpty() && titles.movies.isEmpty()) {
        item(key = "titles-empty") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_discover_empty),
                message = "",
            )
        }
        return
    }
    item(key = "titles-summary") {
        Text(
            text = stringResource(
                Res.string.rclone_titles_summary,
                titles.series.size,
                pluralStringResource(Res.plurals.rclone_movie_count, titles.movies.size, titles.movies.size),
            ),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    grid?.let { cloudPosterGrid(it) }
}

/** Whether the Titles view is offered: only when at least one remote in scope has an index (the view reads nothing else). */
internal object RcloneTitlesAvailability {
    fun offered(scopeRemotes: List<String>, indexRuns: Map<String, IndexRunState>): Boolean =
        scopeRemotes.any { (indexRuns[it] ?: IndexRunState.None) != IndexRunState.None }
}

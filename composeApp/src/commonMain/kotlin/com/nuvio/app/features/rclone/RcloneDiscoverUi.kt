package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.MoreVert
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.Menu
import com.nuvio.app.core.ui.MenuItem
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.rclone_download_action
import nuvio.composeapp.generated.resources.rclone_chip_older
import nuvio.composeapp.generated.resources.rclone_discover_empty
import nuvio.composeapp.generated.resources.rclone_live_failed
import nuvio.composeapp.generated.resources.rclone_live_hint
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
import nuvio.composeapp.generated.resources.rclone_folder_filter_sub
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
import nuvio.composeapp.generated.resources.rclone_more_actions
import nuvio.composeapp.generated.resources.rclone_restore
import nuvio.composeapp.generated.resources.rclone_series_summary
import nuvio.composeapp.generated.resources.rclone_titles_summary
import nuvio.composeapp.generated.resources.rclone_view_folders
import nuvio.composeapp.generated.resources.rclone_view_titles
import nuvio.composeapp.generated.resources.rclone_connect_button
import nuvio.composeapp.generated.resources.rclone_discover_no_remotes
import nuvio.composeapp.generated.resources.rclone_discover_no_results
import nuvio.composeapp.generated.resources.rclone_discover_not_indexed
import nuvio.composeapp.generated.resources.rclone_discover_root
import nuvio.composeapp.generated.resources.rclone_index_now
import nuvio.composeapp.generated.resources.rclone_downloaded_copy
import nuvio.composeapp.generated.resources.rclone_episode_count
import nuvio.composeapp.generated.resources.rclone_folder_count
import nuvio.composeapp.generated.resources.rclone_movie_count
import nuvio.composeapp.generated.resources.rclone_season_count
import nuvio.composeapp.generated.resources.rclone_video_count
import nuvio.composeapp.generated.resources.rclone_view_grid
import nuvio.composeapp.generated.resources.rclone_view_list
import nuvio.composeapp.generated.resources.rclone_unavailable_offline
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal class RcloneDiscoverActions(
    val onGoTo: (path: String) -> Unit,
    val onEnter: (folder: String) -> Unit,
    val onUp: () -> Unit,
    val onIndexNow: (remotes: List<String>) -> Unit,
    /** A video was tapped: its title page opens, and that is where its metadata is looked up. */
    val onVideo: (MetaPreview) -> Unit,
    /** The download icon of a video row: the file and its subtitles go to Downloaded. */
    val onDownload: (IndexHit) -> Unit = RcloneDownloads::enqueueWithToast,
    val onTitles: (Boolean) -> Unit = {},
    /** The List/Grid toggle next to the Folders and Titles chips: true is the grid. */
    val onGridView: (Boolean) -> Unit = {},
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
    val onSubfolders: (Boolean) -> Unit = RcloneDiscover::setIncludeSubfolders,
)

/** The content under Discover's filter row while Type is Cloud: a search result list, or the folder view. */
internal fun LazyListScope.rcloneDiscoverContent(
    state: RcloneDiscoverState,
    index: RcloneIndexState,
    actions: RcloneDiscoverActions,
    /** Tiles per row of the folder grid, from the width of the screen ([rcloneGridColumns]). */
    gridColumns: Int = 2,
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
    val scopeRemotes = state.scope?.let { listOf(it) } ?: state.activeRemotes
    val unindexed = scopeRemotes.all { (index.status[it]?.state ?: IndexRunState.None) == IndexRunState.None }
    // Folders of a remote without an index are listed live; only the Titles view, which is index-only, has nothing to show.
    if (unindexed && !state.searching && state.titlesMode) {
        item(key = "cloud-not-indexed") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                HomeEmptyStateCard(
                    title = stringResource(Res.string.rclone_discover_not_indexed),
                    message = "",
                    actionLabel = stringResource(Res.string.rclone_index_now),
                    onActionClick = { actions.onIndexNow(scopeRemotes) },
                )
                if (index.busy) {
                    Row(modifier = Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
        return
    }
    item(key = "cloud-modes") { ModeBar(state, scopeRemotes, actions) }
    if (state.searching) {
        item(key = "cloud-chips") { FilterChips(state.filter, actions) }
        if (state.titlesMode && state.hits.isNotEmpty()) titleRows(state.titles, actions) else searchRows(state, actions)
        return
    }
    if (state.titlesMode) {
        titleRows(state.titles, actions)
        return
    }
    item(key = "cloud-path") { PathBar(state, actions) }
    val view = state.shown
    // Where the folders on screen live, for their menus; null above the remotes.
    val here = RcloneDiscover.resolve(state.scope, state.path)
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
                message = "",
            )
        }

        else -> {
            (view.liveFrom ?: view.savedFrom)?.let { remote ->
                item(key = "cloud-live-hint") {
                    LiveHint(
                        remote = remote,
                        saved = view.savedFrom != null,
                        canIndex = index.running != remote && remote !in index.queued,
                        onIndexNow = { actions.onIndexNow(listOf(remote)) },
                    )
                }
            }
            item(key = "cloud-summary") {
                Text(
                    text = listOfNotNull(
                        pluralStringResource(Res.plurals.rclone_folder_count, view.folders.size, view.folders.size).takeIf { view.folders.isNotEmpty() },
                        pluralStringResource(Res.plurals.rclone_video_count, view.videos.size, view.videos.size).takeIf { view.videos.isNotEmpty() },
                    ).joinToString(" · "),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Folders first, then the videos; the index hands them over in natural A to Z order.
            if (state.prefs.gridView) {
                val columns = gridColumns.coerceAtLeast(1)
                items(
                    count = (view.folders.size + columns - 1) / columns,
                    key = { "cg:" + state.path + "/" + view.folders[it * columns] },
                ) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (column in 0 until columns) {
                            val name = view.folders.getOrNull(row * columns + column)
                            if (name == null) {
                                Box(modifier = Modifier.weight(1f))
                            } else {
                                val menuPath = here?.let { RclonePaths.join(it.second, name) }
                                val hint = here?.let { state.prefs.hintsOf(it.first)[menuPath] }
                                FolderTile(
                                    name = name,
                                    hint = hint?.let { hintLabel(it) },
                                    onClick = { actions.onEnter(name) },
                                    modifier = Modifier.weight(1f),
                                    menu = {
                                        if (here != null && menuPath != null) {
                                            FolderMenu(remote = here.first, folder = menuPath, hint = hint, actions = actions, playable = view.liveFrom == null)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            } else {
                items(count = view.folders.size, key = { "cd:" + state.path + "/" + view.folders[it] }) { position ->
                    val name = view.folders[position]
                    val menuPath = here?.let { RclonePaths.join(it.second, name) }
                    val hint = here?.let { state.prefs.hintsOf(it.first)[menuPath] }
                    CloudRow(
                        icon = Icons.Rounded.Folder,
                        title = name,
                        subtitle = hint?.let { hintLabel(it) },
                        trailing = Icons.Rounded.ChevronRight,
                        trailingDescription = null,
                        onClick = { actions.onEnter(name) },
                        extra = {
                            if (here != null && menuPath != null) {
                                FolderMenu(remote = here.first, folder = menuPath, hint = hint, actions = actions, playable = view.liveFrom == null)
                            }
                        },
                    )
                }
            }
            items(count = view.videos.size, key = { "cv:" + view.videos[it].path }) { position ->
                val hit = view.videos[position]
                val mark = rememberOfflineMarks().of(hit)
                val subtitle = offlineSubtitle(remember(hit) { hitSubtitle(hit) }, mark)
                CloudRow(
                    icon = Icons.Rounded.Movie,
                    title = hit.name,
                    subtitle = subtitle,
                    dimmed = mark == OfflineMark.Unavailable,
                    trailing = Icons.Rounded.PlayArrow,
                    trailingDescription = stringResource(Res.string.action_play),
                    onClick = { actions.onVideo(hit.toMetaPreview()) },
                    watch = rememberCloudWatchLookup().of(hit),
                    onDownload = { actions.onDownload(hit) },
                )
            }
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

private fun LazyListScope.searchRows(state: RcloneDiscoverState, actions: RcloneDiscoverActions) {
    if (state.hits.isEmpty()) {
        item(key = "cloud-search-empty") {
            Text(
                text = stringResource(Res.string.rclone_discover_no_results),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    items(count = state.hits.size, key = { "cs:" + state.hits[it].remote + ":" + state.hits[it].path }) { position ->
        val hit = state.hits[position]
        val mark = rememberOfflineMarks().of(hit)
        CloudRow(
            icon = Icons.Rounded.Movie,
            title = hit.name,
            dimmed = mark == OfflineMark.Unavailable,
            subtitle = listOfNotNull(
                hit.remote + RclonePaths.parent(hit.path).let { if (it.isEmpty()) "" else ":$it" },
                offlineSubtitle(hitSubtitle(hit), mark),
            ).joinToString(" · "),
            trailing = Icons.Rounded.PlayArrow,
            trailingDescription = stringResource(Res.string.action_play),
            onClick = { actions.onVideo(hit.toMetaPreview()) },
            watch = rememberCloudWatchLookup().of(hit),
            onDownload = { actions.onDownload(hit) },
        )
    }
}

/** The detail line with the offline note in front: "Unavailable offline" or "Downloaded". */
@Composable
private fun offlineSubtitle(detail: String?, mark: OfflineMark): String? {
    val note = when (mark) {
        OfflineMark.Normal -> return detail
        OfflineMark.Unavailable -> stringResource(Res.string.rclone_unavailable_offline)
        OfflineMark.LocalCopy -> stringResource(Res.string.rclone_downloaded_copy)
    }
    return listOfNotNull(note, detail).joinToString(" · ")
}

/** "2160p · HDR · HEVC · 12.1 GB": what the file name and size say. */
internal fun hitSubtitle(hit: IndexHit): String? =
    listOfNotNull(hit.badges.trim().ifEmpty { null }, formatRcloneSize(hit.size).ifEmpty { null })
        .joinToString(" · ")
        .ifEmpty { null }

/** "Live from <remote> · not indexed yet" (or the saved-rows variant), with a compact Index now while no run is under way. */
@Composable
private fun LiveHint(remote: String, saved: Boolean, canIndex: Boolean, onIndexNow: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(if (saved) Res.string.rclone_live_saved_hint else Res.string.rclone_live_hint, remote),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (canIndex) {
            TextButton(onClick = onIndexNow, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text(text = stringResource(Res.string.rclone_index_now), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun PathBar(state: RcloneDiscoverState, actions: RcloneDiscoverActions) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.path.isNotEmpty()) {
            IconButton(onClick = actions.onUp, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(Res.string.action_back),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Crumb(state.scope ?: stringResource(Res.string.rclone_discover_root)) { actions.onGoTo("") }
            val parts = state.path.split('/').filter { it.isNotEmpty() }
            parts.forEachIndexed { position, part ->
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

@Composable
private fun CloudRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    trailing: ImageVector,
    trailingDescription: String?,
    onClick: () -> Unit,
    dimmed: Boolean = false,
    watch: CloudWatch = CloudWatch.None,
    onDownload: (() -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .alpha(if (dimmed) 0.45f else 1f)
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (watch.inProgress) {
                    LinearProgressIndicator(
                        progress = { watch.fraction },
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
            }
            if (watch.watched) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (onDownload != null) {
                IconButton(onClick = onDownload, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = stringResource(Res.string.rclone_download_action),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            extra?.invoke()
            Icon(
                imageVector = trailing,
                contentDescription = trailingDescription,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Tiles per row of the folder grid: two on a phone, more as the width allows (a tile wants about 156 dp). */
internal fun rcloneGridColumns(widthDp: Float): Int = ((widthDp - 24f) / 156f).toInt().coerceIn(2, 8)

/** A folder as a tile: icon and menu on top, the name under them on at most two lines. */
@Composable
private fun FolderTile(
    name: String,
    hint: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 92.dp).padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(modifier = Modifier.weight(1f))
                menu()
            }
            Column(modifier = Modifier.padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hint != null) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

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
    val canSub = state.view.liveFrom == null && RcloneDiscover.resolve(state.scope, state.path) != null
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
            val all = counts.second
            Text(
                text = if (all != null) {
                    stringResource(Res.string.rclone_folder_filter_count, counts.first, all)
                } else {
                    formatCount(counts.first.toLong())
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (canSub) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { actions.onSubfolders(!state.includeSubfolders) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = state.includeSubfolders, onCheckedChange = actions.onSubfolders)
                Text(text = stringResource(Res.string.rclone_folder_filter_sub), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Folders / Titles, and the excluded folders of what is on screen (a list to restore them from). */
@Composable
private fun ModeBar(state: RcloneDiscoverState, scopeRemotes: List<String>, actions: RcloneDiscoverActions) {
    var showExcluded by remember { mutableStateOf(false) }
    val excluded = scopeRemotes.flatMap { remote -> state.prefs.excluded(remote).map { remote to it } }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChipPill(stringResource(Res.string.rclone_view_folders), selected = !state.titlesMode) { actions.onTitles(false) }
        ChipPill(stringResource(Res.string.rclone_view_titles), selected = state.titlesMode) { actions.onTitles(true) }
        if (!state.titlesMode) {
            val grid = state.prefs.gridView
            IconButton(onClick = { actions.onGridView(!grid) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    // The icon shows what a tap switches to.
                    imageVector = if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    contentDescription = stringResource(if (grid) Res.string.rclone_view_list else Res.string.rclone_view_grid),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!state.titlesMode && !state.searching) {
            IconButton(onClick = { actions.onFilterOpen(!state.filterOpen) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.FilterList,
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

@Composable
private fun FilterChips(filter: IndexFilter, actions: RcloneDiscoverActions) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (chip in FilterChip.values()) {
            val label = when (chip) {
                FilterChip.Uhd -> "4K"
                FilterChip.Fhd -> "1080p"
                FilterChip.Hdr -> "HDR"
                FilterChip.Hevc -> "HEVC"
                FilterChip.H264 -> "H.264"
                FilterChip.Av1 -> "AV1"
                FilterChip.Y2020s -> "2020s"
                FilterChip.Y2010s -> "2010s"
                FilterChip.YOlder -> stringResource(Res.string.rclone_chip_older)
                FilterChip.Big -> "10 GB+"
            }
            ChipPill(label, selected = chip in filter.chips) { actions.onChip(chip) }
        }
    }
}

/** The menu of a folder row: play it as a queue, leave it out of the index, say what kind of folder it is. */
@Composable
private fun FolderMenu(remote: String, folder: String, hint: FolderHint?, actions: RcloneDiscoverActions, playable: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val name = RclonePaths.name(folder)
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(Res.string.rclone_more_actions),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Menu(expanded = open, onDismissRequest = { open = false }) {
            // Play all and Shuffle read the index; a folder listed live is not in it yet, so they come back once indexed.
            if (playable) {
                MenuItem(text = stringResource(Res.string.rclone_menu_play_all), onClick = {
                    open = false
                    actions.onPlaylist(MetaPreview(id = RclonePlaylistRefs.folderRef(remote, folder, null).encode(), type = "series", name = name))
                })
                MenuItem(text = stringResource(Res.string.rclone_menu_shuffle), onClick = {
                    open = false
                    val seed = kotlin.random.Random.nextLong()
                    actions.onPlaylist(MetaPreview(id = RclonePlaylistRefs.folderRef(remote, folder, seed).encode(), type = "series", name = name))
                })
            }
            MenuItem(text = stringResource(Res.string.rclone_download_folder), onClick = {
                open = false
                actions.onDownloadFolder(remote, folder)
            })
            for (kind in FolderHint.values()) {
                MenuItem(
                    text = stringResource(Res.string.rclone_menu_mark_as, hintLabel(kind)),
                    selected = hint == kind,
                    onClick = {
                        open = false
                        actions.onHint(remote, folder, kind)
                    },
                )
            }
            if (hint != null) {
                MenuItem(text = stringResource(Res.string.rclone_menu_clear_hint), onClick = {
                    open = false
                    actions.onHint(remote, folder, null)
                })
            }
            MenuItem(text = stringResource(Res.string.rclone_menu_exclude), onClick = {
                open = false
                actions.onExclude(remote, folder, true)
            })
        }
    }
}

/** Series first (grouped by season on their page), then movies. Rows show name and badges only, never a poster lookup. */
private fun LazyListScope.titleRows(titles: TitlesView, actions: RcloneDiscoverActions) {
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
    items(count = titles.series.size, key = { "ts:" + titles.series[it].remote + ":" + titles.series[it].key }) { position ->
        val group = titles.series[position]
        CloudRow(
            icon = Icons.Rounded.Tv,
            title = group.title + (group.year?.let { " ($it)" } ?: ""),
            subtitle = stringResource(
                Res.string.rclone_series_summary,
                pluralStringResource(Res.plurals.rclone_season_count, group.seasons.size, group.seasons.size),
                pluralStringResource(Res.plurals.rclone_episode_count, group.episodeCount, group.episodeCount),
            ),
            trailing = Icons.Rounded.ChevronRight,
            trailingDescription = null,
            onClick = {
                if (RcloneTitles.opensAsSeries(group)) {
                    actions.onPlaylist(
                        MetaPreview(id = RclonePlaylistRefs.seriesRef(group.remote, group.key).encode(), type = "series", name = group.title),
                    )
                } else {
                    // Episode numbers came from the folder type, not the names: the index cannot find them again by title.
                    group.episodes.firstOrNull()?.let { actions.onVideo(it.hit.toMetaPreview()) }
                }
            },
        )
    }
    items(count = titles.movies.size, key = { "tm:" + titles.movies[it].remote + ":" + titles.movies[it].path }) { position ->
        val hit = titles.movies[position]
        CloudRow(
            icon = Icons.Rounded.Movie,
            title = cloudDisplayName(hit),
            subtitle = hitSubtitle(hit),
            trailing = Icons.Rounded.PlayArrow,
            trailingDescription = stringResource(Res.string.action_play),
            onClick = { actions.onVideo(hit.toMetaPreview()) },
        )
    }
}

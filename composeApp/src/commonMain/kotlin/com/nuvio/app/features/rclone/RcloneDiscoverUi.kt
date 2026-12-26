package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.rclone_download_action
import nuvio.composeapp.generated.resources.rclone_discover_empty
import nuvio.composeapp.generated.resources.rclone_discover_no_remotes
import nuvio.composeapp.generated.resources.rclone_discover_no_results
import nuvio.composeapp.generated.resources.rclone_discover_not_indexed
import nuvio.composeapp.generated.resources.rclone_discover_root
import nuvio.composeapp.generated.resources.rclone_index_now
import nuvio.composeapp.generated.resources.rclone_downloaded_copy
import nuvio.composeapp.generated.resources.rclone_summary
import nuvio.composeapp.generated.resources.rclone_unavailable_offline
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
)

/** The content under Discover's filter row while Type is Cloud: a search result list, or the folder view. */
internal fun LazyListScope.rcloneDiscoverContent(
    state: RcloneDiscoverState,
    index: RcloneIndexState,
    actions: RcloneDiscoverActions,
) {
    if (state.activeRemotes.isEmpty()) {
        item(key = "cloud-none") {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.rclone_discover_root),
                message = stringResource(Res.string.rclone_discover_no_remotes),
            )
        }
        return
    }
    val scopeRemotes = state.scope?.let { listOf(it) } ?: state.activeRemotes
    val unindexed = scopeRemotes.all { (index.status[it]?.state ?: IndexRunState.None) == IndexRunState.None }
    if (unindexed && !state.searching) {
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
    if (state.searching) {
        searchRows(state, actions)
        return
    }
    item(key = "cloud-path") { PathBar(state, actions) }
    val view = state.view
    when {
        state.loading && view.folders.isEmpty() && view.videos.isEmpty() -> item(key = "cloud-loading") {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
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
            item(key = "cloud-summary") {
                Text(
                    text = stringResource(Res.string.rclone_summary, view.folders.size, view.videos.size),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Folders first, then the videos, both in the order of a file manager.
            items(count = view.folders.size, key = { "cd:" + state.path + "/" + view.folders[it] }) { position ->
                val name = view.folders[position]
                CloudRow(
                    icon = Icons.Rounded.Folder,
                    title = name,
                    subtitle = null,
                    trailing = Icons.Rounded.ChevronRight,
                    trailingDescription = null,
                    onClick = { actions.onEnter(name) },
                )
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
            Icon(
                imageVector = trailing,
                contentDescription = trailingDescription,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

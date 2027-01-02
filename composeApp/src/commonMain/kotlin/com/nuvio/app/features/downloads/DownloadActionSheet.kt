package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.archive.pick.ArchiveBrowse
import com.nuvio.app.features.webresolver.probeLandingPage
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.archive_browse
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.action_resume
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_action_pause
import nuvio.composeapp.generated.resources.cw_action_go_to_details
import nuvio.composeapp.generated.resources.downloads_copy_url
import nuvio.composeapp.generated.resources.downloads_refresh_link
import nuvio.composeapp.generated.resources.downloads_start_over
import nuvio.composeapp.generated.resources.downloads_share
import nuvio.composeapp.generated.resources.web_resolver_open
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadActionSheet(
    item: DownloadItem?,
    watchStatus: DownloadWatchStatus,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onToggleTransfer: () -> Unit,
    onOpenDetails: () -> Unit,
    onShare: () -> Unit,
    onOpenWebPage: () -> Unit,
    onDelete: () -> Unit,
    onBrowseArchive: (() -> Unit)? = null,
    /** Copies the source link; null hides the row (a link that is not worth copying). */
    onCopyUrl: (() -> Unit)? = null, // fork:dl:copy-url
    /** Looks up a fresh link for a paused or failed download and continues it; null hides the row. */
    onRefreshLink: (() -> Unit)? = null, // fork:resume:refresh
    /** Offered when the new link is another file; asks before it deletes the partial download. */
    onStartOver: (() -> Unit)? = null, // fork:resume:other-file
) {
    if (item == null) return
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    fun dismissAfter(action: () -> Unit) {
        action()
        coroutineScope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
        }
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            val canPlayPartially = item.rememberCanPlayPartially()
            // A failed link may be a file host's landing page; the browser can lead to the real file.
            val sourceIsWebPage by produceState(false, item.id, item.status, item.sourceUrl) {
                value = item.status == DownloadStatus.Failed && probeLandingPage(item.sourceUrl, item.sourceHeaders)
            }
            DownloadSheetHeader(item = item, watchStatus = watchStatus)
            NuvioBottomSheetDivider()
            if (item.status != DownloadStatus.Completed && canPlayPartially) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    title = stringResource(Res.string.action_play),
                    onClick = { dismissAfter(onPlay) },
                )
            }
            when (item.status) {
                DownloadStatus.Completed -> NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    title = stringResource(
                        if (watchStatus.progress > 0f) Res.string.action_resume else Res.string.action_play,
                    ),
                    onClick = { dismissAfter(onPlay) },
                )
                DownloadStatus.Downloading, DownloadStatus.Queued -> NuvioBottomSheetActionRow(
                    icon = if (item.extracting) Icons.Rounded.Close else Icons.Rounded.Pause,
                    title = stringResource(if (item.extracting) Res.string.action_cancel else Res.string.compose_action_pause),
                    onClick = { dismissAfter(onToggleTransfer) },
                )
                DownloadStatus.Paused -> NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.action_resume),
                    onClick = { dismissAfter(onToggleTransfer) },
                )
                DownloadStatus.Failed -> NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Refresh,
                    title = stringResource(Res.string.action_retry),
                    onClick = { dismissAfter(onToggleTransfer) },
                )
            }
            if (onRefreshLink != null && item.canRefreshLink()) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Refresh,
                    title = stringResource(Res.string.downloads_refresh_link),
                    onClick = { dismissAfter(onRefreshLink) },
                )
            } // fork:resume:refresh
            if (onStartOver != null && item.errorMessage == DOWNLOAD_OTHER_FILE) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = stringResource(Res.string.downloads_start_over),
                    onClick = { dismissAfter(onStartOver) },
                )
            } // fork:resume:other-file
            if (sourceIsWebPage) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(Res.string.web_resolver_open),
                    onClick = { dismissAfter(onOpenWebPage) },
                )
            }
            if (item.status == DownloadStatus.Completed) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Share,
                    title = stringResource(Res.string.downloads_share),
                    onClick = { dismissAfter(onShare) },
                )
            }
            if (onCopyUrl != null) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.ContentCopy,
                    title = stringResource(Res.string.downloads_copy_url),
                    onClick = { dismissAfter(onCopyUrl) },
                )
            } // fork:dl:copy-url
            if (onBrowseArchive != null && ArchiveBrowse.looksLikeArchive(item)) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Folder,
                    title = stringResource(Res.string.archive_browse),
                    onClick = { dismissAfter(onBrowseArchive) },
                )
            }
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Info,
                title = stringResource(Res.string.cw_action_go_to_details),
                onClick = { dismissAfter(onOpenDetails) },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.DeleteOutline,
                title = stringResource(Res.string.action_delete),
                onClick = { dismissAfter(onDelete) },
            )
        }
    }
}

@Composable
private fun DownloadSheetHeader(
    item: DownloadItem,
    watchStatus: DownloadWatchStatus,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s14),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s14),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DownloadPoster(item = item)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            item.episodeLabel()?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = listOfNotNull(
                    formatBytes(item.sizeOnDiskBytes).takeIf { item.sizeOnDiskBytes > 0L },
                    item.providerName.takeIf { it.isNotBlank() },
                ).joinToString(DownloadTextSeparator),
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = tokens.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

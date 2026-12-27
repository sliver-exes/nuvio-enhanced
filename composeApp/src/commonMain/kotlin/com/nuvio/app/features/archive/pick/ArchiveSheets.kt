package com.nuvio.app.features.archive.pick

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.NotStreamable
import com.nuvio.app.features.downloads.formatBytes
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_all_videos
import nuvio.composeapp.generated.resources.archive_browser_title
import nuvio.composeapp.generated.resources.archive_disc_image
import nuvio.composeapp.generated.resources.archive_download_selected
import nuvio.composeapp.generated.resources.archive_encrypted
import nuvio.composeapp.generated.resources.archive_extract
import nuvio.composeapp.generated.resources.archive_none
import nuvio.composeapp.generated.resources.archive_peek_summary
import nuvio.composeapp.generated.resources.archive_peek_title
import nuvio.composeapp.generated.resources.archive_play
import nuvio.composeapp.generated.resources.archive_season_pack
import nuvio.composeapp.generated.resources.archive_size_unknown
import org.jetbrains.compose.resources.stringResource

private fun ArchiveEntryKind.icon(): ImageVector = when (this) {
    ArchiveEntryKind.Video -> Icons.Rounded.Movie
    ArchiveEntryKind.Subtitle -> Icons.Filled.Subtitles
    else -> Icons.Filled.Description
}

/**
 * Sheet shown before an archive URL is downloaded: its contents with videos preselected and a size total.
 * [state] comes from a peek (the zip's central directory); [onConfirm] gets the entries to fetch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchivePeekSheet(
    initial: ArchivePickerState,
    onDismiss: () -> Unit,
    onConfirm: (List<ArchiveEntry>, ArchivePickerState) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    var state by remember(initial) { mutableStateOf(initial) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(after: () -> Unit = {}) {
        scope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = { after(); onDismiss() })
        }
    }
    NuvioModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (state.isSeasonPack) Res.string.archive_season_pack else Res.string.archive_peek_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.colors.textPrimary,
                    )
                    Text(
                        stringResource(Res.string.archive_peek_summary, state.selectedCount, state.rows.size, formatBytes(state.selectedBytes)) +
                            if (state.hasUnknownSize) " +" else "",
                        style = MaterialTheme.nuvioTypeScale.bodySm,
                        color = tokens.colors.textMuted,
                    )
                }
                TextButton(onClick = { state = state.selectAllVideos() }) { Text(stringResource(Res.string.archive_all_videos)) }
            }
            NuvioBottomSheetDivider()
            if (state.rows.isEmpty()) {
                Text(
                    stringResource(Res.string.archive_none),
                    Modifier.padding(tokens.spacing.screenHorizontal),
                    color = tokens.colors.textSecondary,
                )
            } else {
                LazyColumn(Modifier.heightIn(max = NuvioTokens.Space.s56 * 8)) {
                    items(state.rows, key = { it.entry.index }) { row ->
                        EntryRow(
                            row = row,
                            onClick = { state = state.toggle(row.entry.index) },
                            leading = { Checkbox(checked = row.selected, onCheckedChange = { state = state.toggle(row.entry.index) }) },
                        )
                    }
                }
            }
            NuvioBottomSheetDivider()
            Button(
                onClick = { val s = state; close { onConfirm(s.selectedEntries, s) } },
                enabled = state.canConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null)
                Text(
                    stringResource(Res.string.archive_download_selected, formatBytes(state.selectedBytes)),
                    Modifier.padding(start = NuvioTokens.Space.s8),
                )
            }
        }
    }
}

/**
 * Contents of an archive already in Downloads. Tap Play (shown when [canPlay] says the entry plays without
 * extracting) or Extract on one file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchiveBrowserSheet(
    state: ArchivePickerState,
    canPlay: (ArchiveEntry) -> Boolean,
    reasons: Map<Int, NotStreamable> = emptyMap(),
    onDismiss: () -> Unit,
    onPlay: (ArchiveEntry) -> Unit,
    onExtract: (ArchiveEntry) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(after: () -> Unit = {}) {
        scope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = { after(); onDismiss() })
        }
    }
    NuvioModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Text(
                stringResource(Res.string.archive_browser_title),
                Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
            )
            NuvioBottomSheetDivider()
            LazyColumn(Modifier.heightIn(max = NuvioTokens.Space.s56 * 9)) {
                items(state.rows, key = { it.entry.index }) { row ->
                    EntryRow(
                        row = row,
                        onClick = {},
                        whyNot = reasons[row.entry.index],
                        trailing = {
                            if (row.kind == ArchiveEntryKind.Video && canPlay(row.entry)) {
                                IconButton(onClick = { close { onPlay(row.entry) } }) {
                                    Icon(Icons.Rounded.PlayArrow, stringResource(Res.string.archive_play), tint = tokens.colors.accent)
                                }
                            }
                            IconButton(onClick = { close { onExtract(row.entry) } }) {
                                Icon(Icons.Rounded.Download, stringResource(Res.string.archive_extract), tint = tokens.colors.accent)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryRow(
    row: ArchivePickRow,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    whyNot: NotStreamable? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val dim = row.kind == ArchiveEntryKind.Junk || row.kind == ArchiveEntryKind.Other || row.kind == ArchiveEntryKind.Disc
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = NuvioTokens.Space.s56)
            .padding(horizontal = tokens.spacing.screenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Icon(
            row.kind.icon(),
            contentDescription = null,
            tint = if (dim) tokens.colors.textMuted else tokens.colors.accent,
        )
        Column(Modifier.weight(1f)) {
            Text(
                row.entry.name,
                style = MaterialTheme.typography.bodyMedium,
                color = if (dim) tokens.colors.textSecondary else tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val size = if (row.entry.uncompressedSize >= 0L) formatBytes(row.entry.uncompressedSize) else stringResource(Res.string.archive_size_unknown)
            val lock = if (row.entry.isEncrypted) stringResource(Res.string.archive_encrypted) else null
            Text(
                listOfNotNull(row.episodeLabel, if (row.kind == ArchiveEntryKind.Disc) stringResource(Res.string.archive_disc_image) else null, size, lock).joinToString(" · "),
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = tokens.colors.textMuted,
                maxLines = 1,
            )
            if (whyNot != null) {
                val missing = ArchiveStreamability.firstMissing(whyNot)
                Text(
                    if (missing != null) stringResource(ArchiveStreamability.text(whyNot), missing) else stringResource(ArchiveStreamability.text(whyNot)),
                    style = MaterialTheme.nuvioTypeScale.bodySm,
                    color = tokens.colors.accent,
                    maxLines = 1,
                )
            }
        }
        trailing?.invoke()
    }
}

package com.nuvio.app.features.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.downloads.formatBytes
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.browser_mirror_archive_no_range
import nuvio.composeapp.generated.resources.browser_mirror_checking
import nuvio.composeapp.generated.resources.browser_find_cancel
import nuvio.composeapp.generated.resources.browser_find_challenge
import nuvio.composeapp.generated.resources.browser_find_nothing
import nuvio.composeapp.generated.resources.browser_find_open
import nuvio.composeapp.generated.resources.browser_find_timeout
import nuvio.composeapp.generated.resources.browser_find_title
import nuvio.composeapp.generated.resources.browser_mirror_download
import nuvio.composeapp.generated.resources.browser_mirror_none
import nuvio.composeapp.generated.resources.browser_mirror_notice_cannot_play
import nuvio.composeapp.generated.resources.browser_mirror_notice_all_died
import nuvio.composeapp.generated.resources.browser_mirror_notice_failed
import nuvio.composeapp.generated.resources.browser_mirror_notice_fell_back
import nuvio.composeapp.generated.resources.browser_mirror_open_page
import nuvio.composeapp.generated.resources.browser_mirror_other_links
import nuvio.composeapp.generated.resources.browser_mirror_page_hint
import nuvio.composeapp.generated.resources.browser_mirror_notice_queued
import nuvio.composeapp.generated.resources.browser_mirror_notice_started
import nuvio.composeapp.generated.resources.browser_mirror_pill
import nuvio.composeapp.generated.resources.browser_mirror_play
import nuvio.composeapp.generated.resources.browser_mirror_title
import org.jetbrains.compose.resources.stringResource

/** The "N links" pill; tapping it probes the links and opens [BrowserMirrorSheet]. Draws nothing without links. */
@Composable
internal fun BrowserMirrorPill(controller: BrowserMirrorController, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    if (state.candidateCount <= 0 || state.sheetOpen) return
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = NuvioTokens.Space.s8)
            .clip(CircleShape)
            .background(tokens.colors.surfaceElevated)
            .clickable(onClick = controller::openSheet)
            .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Download, contentDescription = null, tint = tokens.colors.accent, modifier = Modifier.size(18.dp))
        Text(
            text = stringResource(Res.string.browser_mirror_pill, state.candidateCount),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textPrimary,
            modifier = Modifier.padding(start = NuvioTokens.Space.s4),
        )
    }
}

/** Working links first-come in probe order, dead ones greyed without actions. Per working row: Play (when it can) and Download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserMirrorSheet(controller: BrowserMirrorController) {
    val state by controller.state.collectAsState()
    if (!state.sheetOpen) return
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    NuvioModalBottomSheet(
        onDismissRequest = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = controller::dismiss) } },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
            ) {
                Text(
                    text = stringResource(Res.string.browser_mirror_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = tokens.colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (state.probing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = tokens.colors.accent)
                }
            }
            state.notice?.let { notice ->
                Text(
                    text = stringResource(noticeText(notice)),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s4),
                )
            }
            if (state.finding) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                ) {
                    Text(
                        text = stringResource(Res.string.browser_find_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(Res.string.browser_find_cancel),
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.colors.accent,
                        modifier = Modifier.clickable { controller.dismiss() }.padding(NuvioTokens.Space.s8),
                    )
                }
            }
            state.findFailure?.let { failure ->
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8)) {
                    Text(
                        text = stringResource(
                            when (failure) {
                                FindFailure.Challenge -> Res.string.browser_find_challenge
                                FindFailure.TimedOut -> Res.string.browser_find_timeout
                                FindFailure.NothingFound -> Res.string.browser_find_nothing
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                    )
                    Text(
                        text = stringResource(Res.string.browser_find_open),
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.colors.accent,
                        modifier = Modifier.clickable { controller.openInBrowser() }.padding(vertical = NuvioTokens.Space.s12),
                    )
                }
            }
            val files = state.files
            val pages = state.pages
            var expanded by remember { mutableStateOf(false) }
            if (files.isEmpty() && pages.isEmpty() && !state.finding && state.findFailure == null) {
                Text(
                    text = stringResource(if (state.probing) Res.string.browser_mirror_checking else Res.string.browser_mirror_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                )
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                files.firstOrNull()?.let { best ->
                    item(key = "best ${best.url}") {
                        MirrorRow(best, primary = state.primary, onPlay = { controller.play(best) }, onDownload = { controller.download(best) })
                    }
                }
                if (files.size > 1) {
                    item(key = "others") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expanded = !expanded }
                                .padding(horizontal = NuvioTokens.Space.s8 * 2, vertical = NuvioTokens.Space.s8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(Res.string.browser_mirror_other_links, files.size - 1),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.colors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (expanded) {
                        itemsIndexed(files.drop(1), key = { index, mirror -> "other $index ${mirror.url}" }) { _, mirror ->
                            MirrorRow(mirror, primary = state.primary, onPlay = { controller.play(mirror) }, onDownload = { controller.download(mirror) })
                        }
                    }
                }
                itemsIndexed(pages, key = { index, mirror -> "page $index ${mirror.url}" }) { _, mirror ->
                    PageRow(mirror, onOpen = { controller.openPage(mirror) })
                }
            }
        }
    }
}

private fun noticeText(notice: MirrorNotice) = when (notice) {
    MirrorNotice.DownloadStarted -> Res.string.browser_mirror_notice_started
    MirrorNotice.DownloadQueued -> Res.string.browser_mirror_notice_queued
    MirrorNotice.DownloadFailed -> Res.string.browser_mirror_notice_failed
    MirrorNotice.CannotPlay -> Res.string.browser_mirror_notice_cannot_play
    MirrorNotice.FellBack -> Res.string.browser_mirror_notice_fell_back
    MirrorNotice.AllDied -> Res.string.browser_mirror_notice_all_died
}

private fun kindIcon(kind: MirrorKind): ImageVector = when (kind) {
    MirrorKind.Video, MirrorKind.Manifest -> Icons.Rounded.Movie
    MirrorKind.Archive -> Icons.Rounded.FolderZip
    MirrorKind.Other -> Icons.Rounded.Link
}

@Composable
private fun MirrorRow(mirror: ProbedMirror, primary: MirrorAction, onPlay: () -> Unit, onDownload: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    // The button for what the person did last (or the default) is the one with the tinted disc.
    val leadingMark = Modifier.background(tokens.colors.accent.copy(alpha = 0.16f), CircleShape)
    val detail = listOfNotNull(
        mirror.sizeBytes?.let { formatBytes(it) },
        mirror.mimeType,
        mirror.host.ifBlank { null },
    ).joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s8)
            .padding(NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(kindIcon(mirror.kind), contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = mirror.fileName.ifBlank { mirror.host },
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (mirror.alive && mirror.kind == MirrorKind.Archive && !mirror.supportsRange) {
                Text(
                    text = stringResource(Res.string.browser_mirror_archive_no_range),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textDisabled,
                )
            }
        }
        if (mirror.alive) {
            if (mirror.canPlay()) {
                IconButton(onClick = onPlay, modifier = Modifier.size(40.dp).then(if (primary == MirrorAction.Play) leadingMark else Modifier)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(Res.string.browser_mirror_play), tint = tokens.colors.accent)
                }
            }
            IconButton(onClick = onDownload, modifier = Modifier.size(40.dp).then(if (primary == MirrorAction.Download) leadingMark else Modifier)) {
                Icon(Icons.Rounded.Download, contentDescription = stringResource(Res.string.browser_mirror_download), tint = tokens.colors.textPrimary)
            }
        }
    }
}

/** A page that needs the person (a button, a countdown, a captcha): Open page loads it in the visible browser. */
@Composable
private fun PageRow(page: ProbedMirror, onOpen: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = NuvioTokens.Space.s8)
            .padding(NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Language, contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.browser_mirror_open_page),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.accent,
            )
            Text(
                text = stringResource(Res.string.browser_mirror_page_hint, page.host),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

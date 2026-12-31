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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import nuvio.composeapp.generated.resources.browser_mirror_dead_http
import nuvio.composeapp.generated.resources.browser_mirror_dead_no_answer
import nuvio.composeapp.generated.resources.browser_mirror_dead_other
import nuvio.composeapp.generated.resources.browser_mirror_dead_page
import nuvio.composeapp.generated.resources.browser_mirror_download
import nuvio.composeapp.generated.resources.browser_mirror_none
import nuvio.composeapp.generated.resources.browser_mirror_notice_cannot_play
import nuvio.composeapp.generated.resources.browser_mirror_notice_failed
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
            if (state.mirrors.isEmpty()) {
                Text(
                    text = stringResource(if (state.probing) Res.string.browser_mirror_checking else Res.string.browser_mirror_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
                )
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                itemsIndexed(state.mirrors, key = { index, mirror -> "$index ${mirror.url}" }) { _, mirror ->
                    MirrorRow(mirror, onPlay = { controller.play(mirror) }, onDownload = { controller.download(mirror) })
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
}

private fun kindIcon(kind: MirrorKind): ImageVector = when (kind) {
    MirrorKind.Video, MirrorKind.Manifest -> Icons.Rounded.Movie
    MirrorKind.Archive -> Icons.Rounded.FolderZip
    MirrorKind.Other -> Icons.Rounded.Link
}

@Composable
private fun MirrorRow(mirror: ProbedMirror, onPlay: () -> Unit, onDownload: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val dim = if (mirror.alive) 1f else 0.4f
    val detail = if (mirror.alive) {
        listOfNotNull(
            mirror.sizeBytes?.let { formatBytes(it) },
            mirror.mimeType,
            mirror.host.ifBlank { null },
        ).joinToString(" · ")
    } else {
        val reason = mirror.deadReason.orEmpty()
        val text = when {
            reason == "web page" -> stringResource(Res.string.browser_mirror_dead_page)
            reason == "no answer" -> stringResource(Res.string.browser_mirror_dead_no_answer)
            reason.startsWith("HTTP ") -> stringResource(Res.string.browser_mirror_dead_http, reason.removePrefix("HTTP "))
            else -> stringResource(Res.string.browser_mirror_dead_other)
        }
        "$text · ${mirror.host}"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s8)
            .padding(NuvioTokens.Space.s8)
            .alpha(dim),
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
                IconButton(onClick = onPlay, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(Res.string.browser_mirror_play), tint = tokens.colors.accent)
                }
            }
            IconButton(onClick = onDownload, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Rounded.Download, contentDescription = stringResource(Res.string.browser_mirror_download), tint = tokens.colors.textPrimary)
            }
        }
    }
}

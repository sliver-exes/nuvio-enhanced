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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.features.fork.ForkTag
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.fork.DownloadLive
import com.nuvio.app.features.fork.LivePhase
import com.nuvio.app.features.fork.formatLive
import com.nuvio.app.features.fork.liveFailReason
import com.nuvio.app.features.fork.liveForUrl
import com.nuvio.app.features.fork.rememberDownloadLive
import com.nuvio.app.features.fork.rememberLiveTexts
import nuvio.composeapp.generated.resources.browser_dialog_close
import nuvio.composeapp.generated.resources.browser_dialog_working_download
import nuvio.composeapp.generated.resources.browser_dialog_working_play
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
import kotlinx.coroutines.flow.map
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

/**
 * The center dialog over the page: the files found on it, each with Play and Download. A tap shows a loading bar
 * (and greys the buttons) until playback is handed over or the download is queued; a download then shows its own
 * speed and percent on its row, in place. Working links first-come in probe order; dead ones are never listed.
 */
@Composable
internal fun BrowserMirrorSheet(controller: BrowserMirrorController) {
    val state by controller.state.collectAsState()
    if (!state.sheetOpen) return
    val tokens = MaterialTheme.nuvio
    val live by rememberDownloadLive()
    val texts = rememberLiveTexts()
    DialogSurface(onDismissRequest = controller::dismiss, properties = DialogProperties(dismissOnClickOutside = state.busy == null)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(Res.string.browser_mirror_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = controller::dismiss, modifier = Modifier.size(NuvioTokens.Space.s36)) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(Res.string.browser_dialog_close), tint = tokens.colors.textSecondary)
            }
        }
        val working = state.probing || state.finding || state.busy != null
        if (working) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
            val busy = state.busy
            Text(
                text = stringResource(
                    when {
                        busy?.action == MirrorAct.Play -> Res.string.browser_dialog_working_play
                        busy?.action == MirrorAct.Download -> Res.string.browser_dialog_working_download
                        state.finding -> Res.string.browser_find_title
                        else -> Res.string.browser_mirror_checking
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
        }
        state.notice?.let { notice ->
            Text(
                text = stringResource(noticeText(notice)),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
            )
        }
        if (state.finding) {
            Text(
                text = stringResource(Res.string.browser_find_cancel),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.colors.accent,
                modifier = Modifier.clickable { controller.dismiss() }.padding(vertical = NuvioTokens.Space.s8),
            )
        }
        state.findFailure?.let { failure ->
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
                modifier = Modifier.clickable { controller.openInBrowser() }.padding(vertical = NuvioTokens.Space.s8),
            )
        }
        val files = state.files
        val pages = state.pages
        var expanded by remember { mutableStateOf(false) }
        if (files.isEmpty() && pages.isEmpty() && !state.finding && !state.probing && state.findFailure == null) {
            Text(
                text = stringResource(Res.string.browser_mirror_none),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
            )
        }
        // The list is re-read when a download is queued (the count changes) and on every tick of the live figures.
        val itemCount by remember { DownloadsRepository.uiState.map { it.items.size } }.collectAsState(0)
        val items = remember(live, itemCount) { DownloadsRepository.uiState.value.items }
        val idle = state.busy == null
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = NuvioTokens.Space.s48 * 8)) {
            files.firstOrNull()?.let { best ->
                item(key = "best ${best.url}") {
                    MirrorRow(best, state.primary, idle, state.busy?.takeIf { it.url == best.url }?.action, liveForUrl(items, live, best.url)?.let { formatLive(it, texts) to it }, { controller.play(best) }, { controller.download(best) })
                }
            }
            if (files.size > 1) {
                item(key = "others") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(vertical = NuvioTokens.Space.s8),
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
                        MirrorRow(mirror, state.primary, idle, state.busy?.takeIf { it.url == mirror.url }?.action, liveForUrl(items, live, mirror.url)?.let { formatLive(it, texts) to it }, { controller.play(mirror) }, { controller.download(mirror) })
                    }
                }
            }
            itemsIndexed(pages, key = { index, mirror -> "page $index ${mirror.url}" }) { _, mirror ->
                PageRow(mirror, onOpen = { controller.openPage(mirror) })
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
private fun MirrorRow(
    mirror: ProbedMirror,
    primary: MirrorAction,
    enabled: Boolean,
    busy: MirrorAct?,
    live: Pair<String, DownloadLive>?,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val detail = listOfNotNull(
        mirror.sizeBytes?.let { formatBytes(it) },
        mirror.mimeType,
        mirror.host.ifBlank { null },
    ).joinToString(" · ")
    val running = live?.second?.phase.let { it == LivePhase.Queued || it == LivePhase.Downloading || it == LivePhase.Paused }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = NuvioTokens.Space.s8)) {
        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8), verticalAlignment = Alignment.CenterVertically) {
            Icon(kindIcon(mirror.kind), contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(NuvioTokens.Space.s24))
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
                // The picked link shows its own progress here, in place, as a tag of the same look as the stream tags.
                live?.let { ForkTag(it.first, modifier = Modifier.padding(top = NuvioTokens.Space.s4)) }
                live?.second?.let(::liveFailReason)?.let { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textDisabled,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (mirror.alive && mirror.kind == MirrorKind.Archive && !mirror.supportsRange && live == null) {
                    Text(
                        text = stringResource(Res.string.browser_mirror_archive_no_range),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textDisabled,
                    )
                }
            }
        }
        val percent = live?.second?.takeIf { running }?.percent
        if (running) {
            if (percent != null) {
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = NuvioTokens.Space.s4), color = tokens.colors.accent)
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = NuvioTokens.Space.s4), color = tokens.colors.accent)
            }
        }
        if (mirror.alive) {
            DialogButtons {
                if (mirror.canPlay()) {
                    DialogButton(
                        text = stringResource(Res.string.browser_mirror_play),
                        onClick = onPlay,
                        style = if (primary == MirrorAction.Play) DialogButtonStyle.Primary else DialogButtonStyle.Secondary,
                        enabled = enabled,
                        loading = busy == MirrorAct.Play,
                    )
                }
                DialogButton(
                    text = stringResource(Res.string.browser_mirror_download),
                    onClick = onDownload,
                    style = if (primary == MirrorAction.Download) DialogButtonStyle.Primary else DialogButtonStyle.Secondary,
                    enabled = enabled && !running,
                    loading = busy == MirrorAct.Download,
                )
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
        Icon(Icons.Rounded.Language, contentDescription = null, tint = tokens.colors.textSecondary, modifier = Modifier.size(NuvioTokens.Space.s24))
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

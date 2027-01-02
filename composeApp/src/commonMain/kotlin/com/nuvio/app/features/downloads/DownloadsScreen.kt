package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchiveJobs
import com.nuvio.app.features.archive.pick.ArchiveBrowseRequests
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import com.nuvio.app.core.ui.nuvio
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioTooltipIconButton
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.WebResolverHost
import com.nuvio.app.features.webresolver.WebResolverRequest
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_no
import nuvio.composeapp.generated.resources.action_yes
import nuvio.composeapp.generated.resources.downloads_refresh_link_done
import nuvio.composeapp.generated.resources.downloads_refresh_link_failed
import nuvio.composeapp.generated.resources.downloads_start_over_confirm_message
import nuvio.composeapp.generated.resources.downloads_start_over_confirm_title
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.addlink_action
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_page_root
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_action_select
import nuvio.composeapp.generated.resources.downloads_deselect_all
import nuvio.composeapp.generated.resources.downloads_select_all
import nuvio.composeapp.generated.resources.downloads_share
import nuvio.composeapp.generated.resources.downloads_url_copied
import nuvio.composeapp.generated.resources.downloads_share_failed
import nuvio.composeapp.generated.resources.downloads_share_nothing
import nuvio.composeapp.generated.resources.downloads_selected_count
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_open_directory_failed
import nuvio.composeapp.generated.resources.downloads_pause_all
import nuvio.composeapp.generated.resources.downloads_resume_all
import nuvio.composeapp.generated.resources.downloads_section_active
import nuvio.composeapp.generated.resources.downloads_section_downloaded
import nuvio.composeapp.generated.resources.downloads_show_downloads
import nuvio.composeapp.generated.resources.downloads_titles
import nuvio.composeapp.generated.resources.downloads_watched_count
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenDetails: (DownloadItem) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }

    var selectedShowId by rememberSaveable { mutableStateOf<String?>(null) }
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var startOverItemId by rememberSaveable { mutableStateOf<String?>(null) } // fork:resume:other-file
    var selection by remember(selectedShowId) { mutableStateOf(DownloadSelection()) }
    var confirmSelectionDelete by remember { mutableStateOf(false) }
    val speeds = DownloadSpeedStore.tracker.speeds
    val watchStatusOf = remember(watchProgressState, watchedState) {
        { item: DownloadItem -> item.watchStatus(watchProgressState) }
    }
    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.firstOrNull { it.isEpisode && it.parentMetaId == showId }?.title
        }
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }
    val showEpisodes = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.filter { it.isEpisode && it.parentMetaId == showId }.sortedForSeriesDownloads()
        }
    }
    val selectableKeys = remember(showEpisodes, uiState.items) {
        showEpisodes?.map { it.id }
            // fork:dl:select-active: queued, running, paused and failed downloads can be ticked too
            ?: (uiState.items.filter { it.status != DownloadStatus.Completed }.map { it.id } + uiState.items.downloadedEntries().map { it.key })
    }
    LaunchedEffect(selectableKeys) { selection = selection.retain(selectableKeys) }
    val selectedDownloadIds = remember(selection, showEpisodes, uiState.items) {
        selectedDownloadItemIds(uiState.items, selection.ids, inShowPage = showEpisodes != null)
    }
    val shareNothingText = stringResource(Res.string.downloads_share_nothing)
    val shareFailedText = stringResource(Res.string.downloads_share_failed)
    val clipboardManager = LocalClipboardManager.current // fork:dl:copy-url
    val urlCopiedText = stringResource(Res.string.downloads_url_copied) // fork:dl:copy-url
    val linkRefreshedText = stringResource(Res.string.downloads_refresh_link_done) // fork:resume:refresh
    val linkRefreshFailedText = stringResource(Res.string.downloads_refresh_link_failed) // fork:resume:refresh
    var addLinkUrl by remember { mutableStateOf<String?>(null) } // fork:downloads:add-link
    val sharedLink by ForkAddLinkRequests.pending.collectAsStateWithLifecycle() // fork:downloads:add-link
    LaunchedEffect(sharedLink) { sharedLink?.let { addLinkUrl = it; ForkAddLinkRequests.consume(it) } } // fork:downloads:add-link

    PlatformBackHandler(enabled = selectedShowId != null) {
        selectedShowId = null
    }
    PlatformBackHandler(enabled = selection.active) {
        selection = selection.exit()
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = if (selection.active) {
                    stringResource(Res.string.downloads_selected_count, selection.count)
                } else if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = {
                    if (selection.active) {
                        selection = selection.exit()
                    } else if (selectedShowId != null) {
                        selectedShowId = null
                    } else {
                        onBack()
                    }
                },
                actions = {
                    if (selection.active) {
                        val allSelected = selection.isAllSelected(selectableKeys)
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.SelectAll,
                            contentDescription = stringResource(
                                if (allSelected) Res.string.downloads_deselect_all else Res.string.downloads_select_all,
                            ),
                            onClick = { selection = selection.toggleAll(selectableKeys) },
                        )
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.Share,
                            contentDescription = stringResource(Res.string.downloads_share),
                            onClick = {
                                shareDownloads(uiState.items, selectedDownloadIds, shareNothingText, shareFailedText)
                            },
                            enabled = selection.count > 0,
                        )
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.Delete,
                            contentDescription = stringResource(Res.string.action_delete),
                            onClick = { confirmSelectionDelete = true },
                            enabled = selection.count > 0,
                        )
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = stringResource(Res.string.action_close),
                            onClick = { selection = selection.exit() },
                        )
                        return@NuvioScreenHeader
                    }
                    if (selectedShowId == null) {
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.Link,
                            contentDescription = stringResource(Res.string.addlink_action),
                            onClick = { addLinkUrl = clipboardLink(clipboardManager.getText()?.text) },
                        )
                    } // fork:downloads:add-link
                    if (selectableKeys.isNotEmpty()) {
                        NuvioTooltipIconButton(
                            icon = Icons.Rounded.Checklist,
                            contentDescription = stringResource(Res.string.downloads_action_select),
                            onClick = { selection = selection.start() },
                        )
                    }
                                    OpenDownloadsFolderButton(tint = MaterialTheme.nuvio.colors.textPrimary)
                    if (selectedShowId == null && onOpenSettings != null) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = stringResource(Res.string.compose_settings_page_root),
                                tint = MaterialTheme.nuvio.colors.textPrimary,
                            )
                        }
                    }
                },
            )
        }

        val showId = selectedShowId
        if (showId == null) {
            downloadsRootContent(
                items = uiState.items,
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenShow = { item ->
                    selectedShowId = item.parentMetaId
                },
                onOpenActions = onOpenActions,
                selection = selection,
                onToggle = { selection = selection.toggle(it) },
                onStartSelection = { selection = selection.start(it) },
            )
        } else {
            downloadsShowContent(
                episodes = showEpisodes.orEmpty(),
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenActions = onOpenActions,
                selection = selection,
                onToggle = { selection = selection.toggle(it) },
                onToggleSeason = { selection = selection.toggleGroup(it) },
                onStartSelection = { selection = selection.start(it) },
            )
        }
    }

    // The resolver host is global: a resolve started from here must not outlive the screen.
    DisposableEffect(Unit) { onDispose { WebResolverHost.cancelAutomaticResolve() } }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onOpenDownload) },
        onToggleTransfer = { actionsItem?.toggleTransfer() },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onShare = {
            actionsItem?.let { shareDownloads(uiState.items, listOf(it.id), shareNothingText, shareFailedText) }
        },
        onOpenWebPage = {
            actionsItem?.let { item ->
                val request = WebResolverRequest(item.sourceUrl, item.sourceHeaders, acceptArchives = true)
                fun retry(capture: WebResolverCapture) = DownloadsRepository.retryWithSource(item.id, capture.url, capture.headers)
                // Automatic tiers first; the visible browser only when they found nothing.
                WebResolverHost.resolveAutomatically(request, onResult = { capture ->
                    if (capture != null) retry(capture) else WebResolverHost.open(request, onCaptured = ::retry)
                })
            }
        },
        onDelete = { deleteItemId = actionsItem?.id },
        onCopyUrl = actionsItem?.takeIf { it.copyableSourceUrl() != null }?.let { item ->
            {
                clipboardManager.setText(AnnotatedString(item.sourceUrl))
                NuvioToastController.show(urlCopiedText)
            }
        }, // fork:dl:copy-url
        onBrowseArchive = { actionsItem?.let(ArchiveBrowseRequests::open) },
        onRefreshLink = {
            actionsItem?.let { item ->
                DownloadsRepository.refreshLink(item.id, automatic = false) { found ->
                    NuvioToastController.show(if (found) linkRefreshedText else linkRefreshFailedText)
                }
            }
        }, // fork:resume:refresh
        onStartOver = { startOverItemId = actionsItem?.id }, // fork:resume:other-file
    )

    val startOverItem = startOverItemId?.let { id -> uiState.items.firstOrNull { it.id == id } } // fork:resume:other-file
    if (startOverItem != null) {
        NuvioStatusModal(
            title = stringResource(Res.string.downloads_start_over_confirm_title),
            message = stringResource(Res.string.downloads_start_over_confirm_message),
            isVisible = true,
            destructive = true,
            confirmText = stringResource(Res.string.action_yes),
            dismissText = stringResource(Res.string.action_no),
            onConfirm = {
                DownloadsRepository.startOver(startOverItem.id)
                startOverItemId = null
            },
            onDismiss = { startOverItemId = null },
        )
    }
    addLinkUrl?.let { ForkAddLinkSheet(initialUrl = it, onDismiss = { addLinkUrl = null }) } // fork:downloads:add-link

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.cancelDownload(deleteItem.id)
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }

    if (confirmSelectionDelete) {
        DownloadDeleteConfirmation(
            count = selectedDownloadIds.size,
            onConfirm = {
                DownloadsRepository.cancelDownloads(selectedDownloadIds)
                confirmSelectionDelete = false
                selection = selection.exit()
            },
            onDismiss = { confirmSelectionDelete = false },
        )
    }
}

@Composable
private fun SelectableRow(
    selecting: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!selecting) {
        content()
        return
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        Box(modifier = Modifier.weight(1f)) {
            content()
            Box(modifier = Modifier.matchParentSize().clickable(onClick = onToggle))
        }
    }
}

private fun LazyListScope.downloadsRootContent(
    items: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
    selection: DownloadSelection,
    onToggle: (String) -> Unit,
    onStartSelection: (String) -> Unit,
) {
    if (items.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
            )
        }
        return
    }

    val activeItems = items.filter { it.status != DownloadStatus.Completed }
    val entries = items.downloadedEntries()

    item(key = "summary") {
        val titleCount = items.distinctBy { it.parentMetaId }.size
        SummaryText(
            listOf(
                pluralStringResource(Res.plurals.downloads_titles, titleCount, titleCount),
                formatBytes(items.sumOf { it.sizeOnDiskBytes }),
            ),
        )
    }

    if (activeItems.isNotEmpty()) {
        item(key = "active_header") {
            val hasDownloading = activeItems.any { it.status == DownloadStatus.Downloading }
            val hasPaused = activeItems.any { it.status == DownloadStatus.Paused }
            SectionHeader(
                title = stringResource(Res.string.downloads_section_active),
                actionText = when {
                    activeItems.size < 2 -> null
                    hasDownloading -> stringResource(Res.string.downloads_pause_all)
                    hasPaused -> stringResource(Res.string.downloads_resume_all)
                    else -> null
                },
                onAction = {
                    if (hasDownloading) {
                        DownloadsRepository.pauseActiveDownloads()
                    } else {
                        DownloadsRepository.resumePausedDownloads()
                    }
                },
            )
        }
        items(items = activeItems, key = { it.id }) { item ->
            SelectableRow(
                selecting = selection.active,
                selected = item.id in selection.ids,
                onToggle = { onToggle(item.id) },
            ) {
                ActiveDownloadRow(
                    item = item,
                    speedBytesPerSecond = speeds[item.id],
                    inShowPage = false,
                    onToggle = item::toggleTransfer,
                    onOpenActions = { onOpenActions(item) },
                    onPlay = { onPlay(item) },
                    onLongClick = { onStartSelection(item.id) },
                )
            }
        }
    }

    if (entries.isNotEmpty()) {
        item(key = "downloaded_header") {
            SectionHeader(title = stringResource(Res.string.downloads_section_downloaded))
        }
        items(items = entries, key = { it.key }) { entry ->
            SelectableRow(
                selecting = selection.active,
                selected = entry.key in selection.ids,
                onToggle = { onToggle(entry.key) },
            ) {
                when (entry) {
                    is DownloadedEntry.Movie -> DownloadedMovieRow(
                        item = entry.item,
                        watchStatus = watchStatusOf(entry.item),
                        onPlay = { onPlay(entry.item) },
                        onOpenActions = { onOpenActions(entry.item) },
                        onLongClick = { onStartSelection(entry.key) },
                    )
                    is DownloadedEntry.Show -> DownloadedShowRow(
                        cover = entry.episodes.first(),
                        episodeCount = entry.episodes.size,
                        sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                        downloadingCount = entry.downloadingCount,
                        onOpen = { onOpenShow(entry.episodes.first()) },
                        onLongClick = { onStartSelection(entry.key) },
                    )
                }
            }
        }
    }

    item(key = "downloads_device_storage_bar") {
        DeviceStorageBar(
            appDownloadsBytes = items.sumOf { it.downloadedBytes },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        )
    }
}

private fun LazyListScope.downloadsShowContent(
    episodes: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
    selection: DownloadSelection,
    onToggle: (String) -> Unit,
    onToggleSeason: (List<String>) -> Unit,
    onStartSelection: (String) -> Unit,
) {
    if (episodes.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(title = stringResource(Res.string.downloads_empty_title))
        }
        return
    }

    item(key = "summary") {
        val watchedCount = episodes.count { watchStatusOf(it).isWatched }
        SummaryText(
            listOfNotNull(
                pluralStringResource(Res.plurals.downloads_episodes, episodes.size, episodes.size),
                formatBytes(episodes.sumOf { it.sizeOnDiskBytes }),
                stringResource(Res.string.downloads_watched_count, watchedCount).takeIf { watchedCount > 0 },
            ),
        )
    }

    episodes
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> season }
        .forEach { (season, seasonEpisodes) ->
            item(key = "season_$season") {
                val seasonIds = seasonEpisodes.map { it.id }
                SectionHeader(
                    title = if (season == 0) {
                        stringResource(Res.string.episodes_specials)
                    } else {
                        stringResource(Res.string.episodes_season, season)
                    },
                    checked = if (selection.active) selection.isAllSelected(seasonIds) else null,
                    onCheckedChange = { onToggleSeason(seasonIds) },
                    detail = listOf(
                        pluralStringResource(Res.plurals.downloads_episodes, seasonEpisodes.size, seasonEpisodes.size),
                        formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
                    ).joinToString(DownloadTextSeparator),
                )
            }
            items(items = seasonEpisodes, key = { it.id }) { item ->
                SelectableRow(
                    selecting = selection.active,
                    selected = item.id in selection.ids,
                    onToggle = { onToggle(item.id) },
                ) {
                    if (item.status == DownloadStatus.Completed) {
                        DownloadedEpisodeRow(
                            item = item,
                            watchStatus = watchStatusOf(item),
                            onPlay = { onPlay(item) },
                            onOpenActions = { onOpenActions(item) },
                            onLongClick = { onStartSelection(item.id) },
                        )
                    } else {
                        ActiveDownloadRow(
                            item = item,
                            speedBytesPerSecond = speeds[item.id],
                            inShowPage = true,
                            onToggle = item::toggleTransfer,
                            onOpenActions = { onOpenActions(item) },
                            onPlay = { onPlay(item) },
                            onLongClick = { onStartSelection(item.id) },
                        )
                    }
                }
            }
        }
}

@Composable
private fun SummaryText(parts: List<String>) {
    Text(
        text = parts.joinToString(DownloadTextSeparator),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textSecondary,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
    checked: Boolean? = null,
    onCheckedChange: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (checked != null) Checkbox(checked = checked, onCheckedChange = { onCheckedChange() })
            NuvioSectionLabel(text = title)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (detail != null) {
                Text(
                    text = detail,
                    style = MaterialTheme.nuvioTypeScale.bodySm,
                    color = MaterialTheme.nuvio.colors.textMuted,
                    maxLines = 1,
                )
            }
            if (actionText != null) NuvioActionLabel(text = actionText, onClick = onAction)
        }
    }
}

@Composable
private fun DownloadsEmptyState(
    title: String,
    message: String? = null,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s24, vertical = NuvioTokens.Space.s64),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = NuvioTokens.Space.s8)
                .size(NuvioTokens.Space.s64)
                .clip(tokens.shapes.avatar)
                .background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.size(NuvioTokens.Icon.xl),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

internal fun showKey(parentMetaId: String) = "show:$parentMetaId"

private sealed interface DownloadedEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadedEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = item.createdAtEpochMs
    }

    data class Show(
        val episodes: List<DownloadItem>,
        val downloadingCount: Int,
    ) : DownloadedEntry {
        override val key: String get() = showKey(episodes.first().parentMetaId)
        override val addedAtEpochMs: Long get() = episodes.maxOf { it.createdAtEpochMs }
    }
}

private fun List<DownloadItem>.downloadedEntries(): List<DownloadedEntry> {
    val completed = filter { it.status == DownloadStatus.Completed }
    val downloadingByShow = filter { it.isEpisode && it.status != DownloadStatus.Completed }
        .groupingBy { it.parentMetaId }
        .eachCount()
    val movies = completed
        .filterNot { it.isEpisode }
        .map { DownloadedEntry.Movie(it) }
    val shows = completed
        .filter { it.isEpisode }
        .groupBy { it.parentMetaId }
        .map { (showId, episodes) ->
            DownloadedEntry.Show(
                episodes = episodes.sortedForSeriesDownloads(),
                downloadingCount = downloadingByShow[showId] ?: 0,
            )
        }
    return (movies + shows).sortedByDescending { it.addedAtEpochMs }
}

private fun DownloadItem.toggleTransfer() {
    if (extracting) {
        ArchiveJobs.cancel(id)
        return
    }
    when (status) {
        DownloadStatus.Downloading, DownloadStatus.Queued -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused, DownloadStatus.Failed -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Completed -> Unit
    }
}

/** The link worth copying: a plain http(s) source, not a torrent or a loopback (cloud) address. */
internal fun DownloadItem.copyableSourceUrl(): String? = sourceUrl.takeIf {
    torrent == null && !isLoopbackDownloadUrl(it) &&
        (it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true))
}

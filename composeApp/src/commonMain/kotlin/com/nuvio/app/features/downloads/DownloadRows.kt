package com.nuvio.app.features.downloads

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.accentBrush
import com.nuvio.app.core.ui.gradientMask
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_resume
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_action_pause
import nuvio.composeapp.generated.resources.details_actions_menu_label
import nuvio.composeapp.generated.resources.downloads_downloading_chip
import nuvio.composeapp.generated.resources.downloads_status_connecting
import nuvio.composeapp.generated.resources.downloads_status_downloading_plain
import nuvio.composeapp.generated.resources.downloads_status_folder_unavailable
import nuvio.composeapp.generated.resources.downloads_status_paused_plain
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_speed
import nuvio.composeapp.generated.resources.downloads_status_extracting
import nuvio.composeapp.generated.resources.downloads_status_failed
import nuvio.composeapp.generated.resources.downloads_status_other_file
import nuvio.composeapp.generated.resources.downloads_status_paused
import nuvio.composeapp.generated.resources.downloads_torrent_waiting
import nuvio.composeapp.generated.resources.downloads_status_queued
import nuvio.composeapp.generated.resources.downloads_status_waiting_network
import nuvio.composeapp.generated.resources.downloads_status_fetching_metadata
import nuvio.composeapp.generated.resources.episodes_cd_watched
import nuvio.composeapp.generated.resources.home_continue_watching_watched
import nuvio.composeapp.generated.resources.media_movie
import nuvio.composeapp.generated.resources.media_series
import nuvio.composeapp.generated.resources.player_torrent_connecting_peers
import nuvio.composeapp.generated.resources.player_torrent_peer_info
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ActiveDownloadRow(
    item: DownloadItem,
    speedBytesPerSecond: Long?,
    inShowPage: Boolean,
    onToggle: () -> Unit,
    onOpenActions: () -> Unit,
    onPlay: () -> Unit = {},
    onLongClick: () -> Unit = onOpenActions,
) {
    val tokens = MaterialTheme.nuvio
    val progress by animateFloatAsState(targetValue = item.progressFraction, label = "downloadProgress")
    val prefetching = item.id in DownloadsRepository.metadataPending.collectAsState().value
    val resolving = item.id in TorrentFetchState.resolving.collectAsState().value
    val allItems = DownloadsRepository.uiState.collectAsState().value.items
    val fetchingInfo = isFetchingTorrentMetadata(item, prefetching, resolving) {
        DownloadQueuePolicy.current().takesFreeSlot(item, allItems)
    }
    val failed = item.status == DownloadStatus.Failed
    val stateText = activeStateText(item, fetchingInfo)
    val detail = if (failed) emptyList() else activeDetailParts(item, speedBytesPerSecond)
    val torrentStats by DownloadTorrentStatsStore.stats.collectAsState()
    val queuedTorrents by DownloadTorrentStatsStore.queued.collectAsState()
    DownloadRow(
        artwork = {
            DownloadThumbnail(urls = item.landscapeArtworkChain(), item = item)
        },
        title = if (inShowPage) item.episodeDisplayTitle() else item.title,
        subtitle = null,
        badges = item.qualityBadges(),
        onClick = onOpenActions,
        onLongClick = onLongClick,
        footer = {
            MetaLine(
                icon = item.statusIcon(),
                parts = listOfNotNull(if (inShowPage) null else item.episodeCode(), stateText),
                color = if (failed) tokens.colors.danger else tokens.colors.textMuted,
            )
            if (detail.isNotEmpty()) {
                StatusParts(parts = detail, color = tokens.colors.textMuted)
            }
            // fork:services:torrent-peers - upstream's seeds/peers line for a running torrent download
            if (item.torrent != null && item.status == DownloadStatus.Downloading) {
                StatusParts(
                    parts = listOf(
                        if (item.id in queuedTorrents) {
                            stringResource(Res.string.downloads_torrent_waiting)
                        } else {
                            torrentStatusText(torrentStats[item.id])
                        },
                    ),
                    color = tokens.colors.textMuted,
                )
            }
        },
        bottom = {
            if (!failed && item.hasKnownSize) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(NuvioTokens.Space.s3)
                        .clip(RoundedCornerShape(NuvioTokens.Space.s2)),
                    color = tokens.colors.accent,
                    trackColor = tokens.colors.borderStrong,
                    gapSize = NuvioTokens.Space.none,
                    drawStopIndicator = {},
                )
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.rememberCanPlayPartially()) {
                    IconButton(onClick = onPlay) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(Res.string.action_play),
                        )
                    }
                }
                TransferButton(item = item, progress = progress, onClick = onToggle)
            }
        },
    )
}

@Composable
internal fun DownloadedMovieRow(
    item: DownloadItem,
    watchStatus: DownloadWatchStatus,
    onPlay: () -> Unit,
    onOpenActions: () -> Unit,
    onLongClick: () -> Unit = onOpenActions,
) {
    DownloadRow(
        artwork = {
            DownloadPoster(item = item)
        },
        title = item.title,
        subtitle = listOfNotNull(
            stringResource(Res.string.media_movie),
            formatBytes(item.sizeOnDiskBytes),
            watchStatusText(watchStatus),
        ).joinToString(DownloadTextSeparator),
        badges = item.qualityBadges(),
        onClick = onPlay,
        onLongClick = onLongClick,
        trailing = {
            MoreActionsButton(onClick = onOpenActions)
        },
    )
}

@Composable
internal fun DownloadedShowRow(
    cover: DownloadItem,
    episodeCount: Int,
    sizeBytes: Long,
    downloadingCount: Int,
    onOpen: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    DownloadRow(
        artwork = {
            DownloadPoster(item = cover)
        },
        title = cover.title,
        subtitle = listOfNotNull(
            stringResource(Res.string.media_series),
            pluralStringResource(Res.plurals.downloads_episodes, episodeCount, episodeCount),
            formatBytes(sizeBytes),
        ).joinToString(DownloadTextSeparator),
        onClick = onOpen,
        onLongClick = onLongClick,
        footer = {
            if (downloadingCount > 0) {
                MetaLine(
                    icon = Icons.Rounded.ArrowDownward,
                    parts = listOf(stringResource(Res.string.downloads_downloading_chip, downloadingCount)),
                    color = tokens.colors.accent,
                )
            }
        },
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12),
            )
        },
    )
}

@Composable
internal fun DownloadedEpisodeRow(
    item: DownloadItem,
    watchStatus: DownloadWatchStatus,
    onPlay: () -> Unit,
    onOpenActions: () -> Unit,
    onLongClick: () -> Unit = onOpenActions,
) {
    DownloadRow(
        artwork = {
            DownloadThumbnail(
                urls = item.landscapeArtworkChain(),
                watchProgress = watchStatus.progress,
                item = item,
            )
        },
        title = item.episodeDisplayTitle(),
        subtitle = listOfNotNull(
            formatBytes(item.sizeOnDiskBytes),
            watchStatusText(watchStatus),
        ).joinToString(DownloadTextSeparator),
        badges = item.qualityBadges(),
        onClick = onPlay,
        onLongClick = onLongClick,
        trailing = {
            MoreActionsButton(onClick = onOpenActions)
        },
    )
}

@Composable
private fun DownloadRow(
    artwork: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    badges: List<String> = emptyList(),
    footer: @Composable ColumnScope.() -> Unit = {},
    bottom: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        artwork()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                badges.forEach { QualityPill(it) }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.nuvioTypeScale.bodySm,
                    color = tokens.colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            footer()
        }
        trailing()
    }
    bottom()
    }
}

@Composable
private fun QualityPill(text: String) {
    val tokens = MaterialTheme.nuvio
    Text(
        text = text,
        modifier = Modifier
            .border(NuvioTokens.Space.hairline, tokens.colors.borderStrong, RoundedCornerShape(NuvioTokens.Space.s4))
            .padding(horizontal = NuvioTokens.Space.s4, vertical = NuvioTokens.Space.s1),
        style = MaterialTheme.nuvioTypeScale.labelXs,
        color = tokens.colors.textSecondary,
        maxLines = 1,
    )
}

@Composable
private fun MetaLine(icon: ImageVector, parts: List<String>, color: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(NuvioTokens.Space.s14),
        )
        StatusParts(parts = parts, color = color)
    }
}

private fun DownloadItem.statusIcon(): ImageVector = when (status) {
    DownloadStatus.Downloading -> Icons.Rounded.ArrowDownward
    DownloadStatus.Paused -> Icons.Rounded.Pause
    DownloadStatus.Failed -> Icons.Rounded.ErrorOutline
    DownloadStatus.Queued -> Icons.Rounded.Schedule
    DownloadStatus.Completed -> Icons.Rounded.CheckCircle
}

@Composable
private fun TransferButton(
    item: DownloadItem,
    progress: Float,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    IconButton(onClick = onClick) {
        if (item.status == DownloadStatus.Failed) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(Res.string.action_retry),
                tint = tokens.colors.danger,
            )
        } else {
            val isDownloading = item.status == DownloadStatus.Downloading
            val trackColor = tokens.colors.borderStrong
            val strokeWidth = NuvioTokens.Space.s2
            val ringColor = if (isDownloading) Color.White else tokens.colors.textMuted
            val ringModifier = Modifier
                .size(NuvioTokens.Space.s32)
                .then(
                    if (isDownloading) {
                        Modifier.gradientMask(MaterialTheme.themePalette.accentBrush())
                    } else {
                        Modifier
                    },
                )
            Box(
                modifier = Modifier
                    .size(NuvioTokens.Space.s32)
                    .drawBehind {
                        val strokePx = strokeWidth.toPx()
                        drawCircle(
                            color = trackColor,
                            radius = (size.minDimension - strokePx) / 2f,
                            style = Stroke(width = strokePx),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (isDownloading && !item.hasKnownSize) {
                    CircularProgressIndicator(
                        modifier = ringModifier,
                        color = ringColor,
                        strokeWidth = strokeWidth,
                        trackColor = Color.Transparent,
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = ringModifier,
                        color = ringColor,
                        strokeWidth = strokeWidth,
                        trackColor = Color.Transparent,
                        gapSize = NuvioTokens.Space.none,
                    )
                }
                Icon(
                    imageVector = when {
                        item.extracting -> Icons.Rounded.Close
                        isDownloading -> Icons.Rounded.Pause
                        else -> Icons.Rounded.Download
                    },
                    contentDescription = stringResource(
                        when {
                            item.extracting -> Res.string.action_cancel
                            isDownloading -> Res.string.compose_action_pause
                            else -> Res.string.action_resume
                        },
                    ),
                    tint = tokens.colors.textPrimary,
                    modifier = Modifier.size(NuvioTokens.Icon.sm),
                )
            }
        }
    }
}

@Composable
private fun MoreActionsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = Icons.Rounded.MoreVert,
            contentDescription = stringResource(Res.string.details_actions_menu_label),
            tint = MaterialTheme.nuvio.colors.textSecondary,
        )
    }
}

/** Wraps between parts, never inside one, so no status is ever cut off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusParts(
    parts: List<String>,
    color: Color = MaterialTheme.nuvio.colors.textMuted,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        parts.forEachIndexed { index, part ->
            Text(
                text = if (index < parts.lastIndex) "$part ·" else part,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = color,
                softWrap = index == parts.lastIndex,
            )
        }
    }
}

@Composable
private fun activeStateText(item: DownloadItem, fetchingInfo: Boolean): String = if (fetchingInfo) {
    stringResource(Res.string.downloads_status_fetching_metadata)
} else when (item.status) {
    DownloadStatus.Queued -> stringResource(Res.string.downloads_status_queued)
    DownloadStatus.Paused -> stringResource(
        if (item.errorMessage == DOWNLOAD_FOLDER_UNAVAILABLE) Res.string.downloads_status_folder_unavailable
        else Res.string.downloads_status_paused_plain,
    )
    DownloadStatus.Failed -> if (item.errorMessage == DOWNLOAD_OTHER_FILE) {
        stringResource(Res.string.downloads_status_other_file) // fork:resume:other-file
    } else {
        item.errorMessage ?: stringResource(Res.string.downloads_status_failed)
    }
    DownloadStatus.Downloading -> stringResource(
        if (item.extracting) Res.string.downloads_status_extracting
        else if (rememberWaitingForNetwork(item.id)) Res.string.downloads_status_waiting_network
        else if (item.downloadedBytes <= 0L) Res.string.downloads_status_connecting else Res.string.downloads_status_downloading_plain,
    )
    DownloadStatus.Completed -> stringResource(Res.string.downloads_status_downloading_plain)
}

@Composable
private fun torrentStatusText(stats: P2pDownloadStreamStats?): String =
    if (stats == null || stats.connectedPeers <= 0) {
        stringResource(Res.string.player_torrent_connecting_peers)
    } else {
        stringResource(Res.string.player_torrent_peer_info, stats.connectedSeeds, stats.connectedPeers)
    }

/** "77%", "1.2/1.6 GB", "4.2 MB/s", "2m left"; parts without data are left out. */
@Composable
private fun activeDetailParts(item: DownloadItem, speedBytesPerSecond: Long?): List<String> {
    if (item.status == DownloadStatus.Queued) return emptyList()
    val total = item.totalBytes?.takeIf { it > 0L }
    val speed = speedBytesPerSecond?.takeIf { it > 0L && item.status == DownloadStatus.Downloading }
    val percent = total?.let { "${(item.progressFraction * 100f).toInt()}%" }
    val size = if (total != null || item.downloadedBytes > 0L) {
        formatDownloadBadgeProgress(item.downloadedBytes, total)
    } else {
        null
    }
    val speedText = speed?.let { formatDownloadSpeed(it, stringResource(Res.string.downloads_speed)) }
    val timeLeft = if (total != null && speed != null) {
        formatTimeLeft((total - item.downloadedBytes).coerceAtLeast(0L) * 1_000L / speed)
    } else {
        null
    }
    return listOfNotNull(percent, size, speedText, timeLeft)
}

@Composable
private fun watchStatusText(status: DownloadWatchStatus): String? = when {
    status.isWatched -> stringResource(Res.string.episodes_cd_watched)
    status.remainingMs > 0L -> formatTimeLeft(status.remainingMs)
    status.progress > 0f -> stringResource(
        Res.string.home_continue_watching_watched,
        "${(status.progress * 100f).toInt()}%",
    )
    else -> null
}

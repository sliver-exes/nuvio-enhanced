package com.nuvio.app.features.fork

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadsClock
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_banner_dismiss
import nuvio.composeapp.generated.resources.downloads_banner_many
import nuvio.composeapp.generated.resources.downloads_banner_open
import nuvio.composeapp.generated.resources.downloads_banner_start_failed
import nuvio.composeapp.generated.resources.downloads_banner_started
import nuvio.composeapp.generated.resources.downloads_banner_status_done
import nuvio.composeapp.generated.resources.downloads_banner_status_downloading
import nuvio.composeapp.generated.resources.downloads_banner_status_failed
import nuvio.composeapp.generated.resources.downloads_banner_status_progress
import nuvio.composeapp.generated.resources.downloads_banner_status_starting
import nuvio.composeapp.generated.resources.downloads_banner_sum_done
import nuvio.composeapp.generated.resources.downloads_banner_sum_downloading
import nuvio.composeapp.generated.resources.downloads_banner_sum_failed
import nuvio.composeapp.generated.resources.downloads_enqueue_missing_url
import nuvio.composeapp.generated.resources.downloads_enqueue_torrents_disabled
import nuvio.composeapp.generated.resources.downloads_enqueue_unsupported_format
import nuvio.composeapp.generated.resources.downloads_live_failed
import org.jetbrains.compose.resources.stringResource

/** The one banner model of the app, on the app clock. */
internal object ForkDownloadBanner {
    val model = DownloadBannerModel(now = { DownloadsClock.nowEpochMs() })
}

internal object ForkDownloadBannerHooks {
    /**
     * Called by DownloadsRepository after every enqueue, whatever started it (streams, browser, cloud,
     * batch). [before] are the ids that existed before the call, to find the new download.
     */
    fun enqueued(
        title: String,
        result: DownloadEnqueueResult,
        before: Set<String>,
        items: List<com.nuvio.app.features.downloads.DownloadItem>,
    ) {
        if (!result.isSuccess) {
            ForkDownloadBanner.model.rejected(title, result)
            return
        }
        val created = items.firstOrNull { it.id !in before } ?: return
        ForkDownloadBanner.model.started(created.id, title)
    }

    /** The banner at the bottom of the app; [onOpenDownloads] goes to the Downloads screen. */
    @Composable
    fun Host(modifier: Modifier = Modifier, bottomExtra: Dp = 0.dp, onOpenDownloads: () -> Unit) {
        val model = ForkDownloadBanner.model
        val state by model.state.collectAsState()
        LaunchedEffect(Unit) {
            DownloadsRepository.uiState.collect { model.onItems(it.items) }
        }
        val current = state ?: return
        LaunchedEffect(current.expiresAtMs) {
            delay((current.expiresAtMs - DownloadsClock.nowEpochMs()).coerceAtLeast(0L))
            model.tick()
        }
        DownloadBannerCard(
            state = current,
            modifier = modifier,
            bottomExtra = bottomExtra,
            onDismiss = model::dismiss,
            onOpenDownloads = { model.openDownloads(onOpenDownloads) },
        )
    }
}

@Composable
private fun DownloadBannerCard(
    state: BannerState,
    onDismiss: () -> Unit,
    onOpenDownloads: () -> Unit,
    modifier: Modifier = Modifier,
    bottomExtra: Dp = 0.dp,
) {
    val single = state.entries.singleOrNull()
    val header = when {
        single != null && single.phase == BannerPhase.Rejected ->
            stringResource(Res.string.downloads_banner_start_failed, single.rejectedText())
        single != null -> stringResource(Res.string.downloads_banner_started, single.title)
        else -> stringResource(Res.string.downloads_banner_many, state.startedCount())
    }
    val status = if (single != null) single.statusText() else state.summaryText()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = nuvioSafeBottomPadding(12.dp + bottomExtra)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                text = header,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (status.isNotBlank() && single?.phase != BannerPhase.Rejected) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (single?.phase == BannerPhase.Failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.downloads_banner_dismiss)) }
                TextButton(onClick = onOpenDownloads) { Text(stringResource(Res.string.downloads_banner_open)) }
            }
        }
    }
}

@Composable
private fun BannerEntry.rejectedText(): String = stringResource(
    when (rejected) {
        DownloadEnqueueResult.UnsupportedFormat -> Res.string.downloads_enqueue_unsupported_format
        DownloadEnqueueResult.TorrentsDisabled -> Res.string.downloads_enqueue_torrents_disabled
        else -> Res.string.downloads_enqueue_missing_url
    },
)

@Composable
private fun BannerEntry.statusText(): String = when (phase) {
    BannerPhase.Starting -> stringResource(Res.string.downloads_banner_status_starting)
    BannerPhase.Downloading -> percent?.let { stringResource(Res.string.downloads_banner_status_progress, "$it%") }
        ?: stringResource(Res.string.downloads_banner_status_downloading)
    BannerPhase.Failed -> stringResource(
        Res.string.downloads_banner_status_failed,
        reason ?: stringResource(Res.string.downloads_live_failed),
    )
    BannerPhase.Done -> stringResource(Res.string.downloads_banner_status_done)
    BannerPhase.Rejected -> ""
}

@Composable
private fun BannerState.summaryText(): String {
    val counts = counts()
    val parts = buildList {
        if (counts.downloading > 0) add(stringResource(Res.string.downloads_banner_sum_downloading, counts.downloading))
        if (counts.failed > 0) add(stringResource(Res.string.downloads_banner_sum_failed, counts.failed))
        if (counts.done > 0) add(stringResource(Res.string.downloads_banner_sum_done, counts.done))
    }
    return parts.joinToString(", ")
}

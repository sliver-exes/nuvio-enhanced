package com.nuvio.app.features.fork

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadSpeedStore
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.formatDownloadSpeed
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_live_done
import nuvio.composeapp.generated.resources.download_live_downloading
import nuvio.composeapp.generated.resources.download_live_failed
import nuvio.composeapp.generated.resources.download_live_paused
import nuvio.composeapp.generated.resources.download_live_queued
import nuvio.composeapp.generated.resources.downloads_speed
import org.jetbrains.compose.resources.stringResource

/** How often a row repaints its download figures. */
internal const val DOWNLOAD_LIVE_TICK_MS = 1_000L

internal enum class LivePhase { Queued, Downloading, Paused, Done, Failed }

/** What a picked link shows in place of the old banner: the phase, the percentage and the speed. */
internal data class DownloadLive(
    val downloadId: String,
    val phase: LivePhase,
    /** 0..100, null while the size is unknown. */
    val percent: Int?,
    /** Bytes per second, null when nothing has been measured (or the phase is not a transfer). */
    val speedBytesPerSecond: Long?,
    val reason: String? = null,
)

internal fun DownloadItem.isLiveActive(): Boolean = status == DownloadStatus.Queued || status == DownloadStatus.Downloading

/** Pure: the live figures of [item] with the measured [speed]. */
internal fun liveOf(item: DownloadItem, speed: Long?): DownloadLive {
    val total = item.totalBytes?.takeIf { it > 0L }
    val percent = total?.let { (item.downloadedBytes.coerceAtLeast(0L) * 100L / it).toInt().coerceIn(0, 100) }
    return when (item.status) {
        DownloadStatus.Queued -> DownloadLive(item.id, LivePhase.Queued, null, null)
        DownloadStatus.Downloading -> DownloadLive(item.id, LivePhase.Downloading, percent, speed?.takeIf { it > 0L })
        DownloadStatus.Paused -> DownloadLive(item.id, LivePhase.Paused, percent, null)
        DownloadStatus.Completed -> DownloadLive(item.id, LivePhase.Done, 100, null)
        DownloadStatus.Failed -> DownloadLive(item.id, LivePhase.Failed, percent, null, item.errorMessage)
    }
}

/** The texts of [formatLive]; resolved once per composition so the formatter itself stays pure. */
internal data class LiveTexts(
    val queued: String,
    val downloading: String,
    val paused: String,
    val done: String,
    val failed: String,
    val speedTemplate: String,
)

/** "Downloading 42% · 3.2 MB/s", "Queued", "Done", "Failed". The reason is free text: see [liveFailReason]. */
internal fun formatLive(live: DownloadLive, texts: LiveTexts): String = when (live.phase) {
    LivePhase.Queued -> texts.queued
    LivePhase.Done -> texts.done
    LivePhase.Failed -> texts.failed
    LivePhase.Paused -> listOfNotNull(texts.paused, live.percent?.let { "$it%" }).joinToString(" ")
    LivePhase.Downloading -> listOfNotNull(
        listOfNotNull(texts.downloading, live.percent?.let { "$it%" }).joinToString(" "),
        live.speedBytesPerSecond?.let { formatDownloadSpeed(it, texts.speedTemplate) },
    ).joinToString(" · ")
}

/** The reason of a failed download, shown on its own line (never inside a tag), null when none was kept. */
internal fun liveFailReason(live: DownloadLive): String? =
    if (live.phase == LivePhase.Failed) live.reason?.trim()?.takeIf { it.isNotEmpty() } else null

/**
 * Per download id, the newest figures: one entry per item, a finished one wins over a running one of the same
 * source (see [liveBySource]).
 */
internal fun liveMap(items: List<DownloadItem>, speedOf: (String) -> Long?): Map<String, DownloadLive> =
    items.associate { it.id to liveOf(it, speedOf(it.id)) }

/**
 * The item [url] was queued as, for a row of the browser dialog: the newest download with that resolved link
 * (running first, then the last finished or failed one).
 */
internal fun liveForUrl(items: List<DownloadItem>, live: Map<String, DownloadLive>, url: String): DownloadLive? {
    val key = downloadUrlKey(url)
    val matches = items.filter { it.torrent == null && downloadUrlKey(it.sourceUrl) == key }
    val best = matches.firstOrNull { it.status.isOngoing() }
        ?: matches.maxByOrNull { it.updatedAtEpochMs }
        ?: return null
    return live[best.id]
}

/**
 * The live figures of every download, repainted at most once a second: a loop that runs only while something is
 * queued or downloading, plus one last publish when the last one ends (so Done / Failed show).
 */
@Composable
internal fun rememberDownloadLive(): State<Map<String, DownloadLive>> = produceState(
    initialValue = liveMap(DownloadsRepository.uiState.value.items) { DownloadSpeedStore.tracker.speeds[it] },
) {
    fun publish() {
        val next = liveMap(DownloadsRepository.uiState.value.items) { DownloadSpeedStore.tracker.speeds[it] }
        if (next != value) value = next
    }
    DownloadsRepository.uiState
        .map { state -> state.items.any { it.isLiveActive() } }
        .distinctUntilChanged()
        .collectLatest { active ->
            publish()
            while (active) {
                delay(DOWNLOAD_LIVE_TICK_MS)
                publish()
            }
        }
}

@Composable
internal fun rememberLiveTexts(): LiveTexts = LiveTexts(
    queued = stringResource(Res.string.download_live_queued),
    downloading = stringResource(Res.string.download_live_downloading),
    paused = stringResource(Res.string.download_live_paused),
    done = stringResource(Res.string.download_live_done),
    failed = stringResource(Res.string.download_live_failed),
    speedTemplate = stringResource(Res.string.downloads_speed),
)

package com.nuvio.app.features.rclone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_download_all
import nuvio.composeapp.generated.resources.rclone_download_season
import nuvio.composeapp.generated.resources.rclone_series_cloud_count
import nuvio.composeapp.generated.resources.rclone_row_title
import org.jetbrains.compose.resources.stringResource

/**
 * On a series' title page: when the index holds episodes of the series, a line with "Download all" (every season) and,
 * for the season on screen, "Download season N". It uses the confirm sheet and the per-file path of "Download folder".
 * Without an rclone config the first line returns, so nothing is read.
 */
@Composable
internal fun RcloneSeriesDownloadRow(title: String, metaId: String, season: Int?, modifier: Modifier = Modifier) {
    val remotes by RcloneLibrary.activeRemotes.collectAsStateWithLifecycle()
    if (remotes.isEmpty() || title.isBlank()) return
    var count by remember(title, metaId, remotes) { mutableStateOf(0) }
    var seasonCount by remember(title, metaId, season, remotes) { mutableStateOf(0) }
    LaunchedEffect(title, metaId, season, remotes) {
        val keys = RcloneStreamMatcher.titleKeys(title)
        val (byId, byTitle) = RcloneIndexing.candidatesFor(keys, metaId, remotes, 3000)
        val all = byId + byTitle
        count = RcloneSeriesDownloadLogic.select(all, keys, metaId, null, emptySet()).count
        seasonCount = if (season == null) 0 else RcloneSeriesDownloadLogic.select(all, keys, metaId, season, emptySet()).count
    }
    RcloneFolderDownloadHost(forSeries = true)
    if (count == 0) return
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(Res.string.rclone_series_cloud_count, count),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (season != null && seasonCount > 0 && seasonCount < count) {
            TextButton(onClick = { RcloneFolderDownloads.openSeries(SeriesDownloadRequest(title, metaId, season)) }) {
                Text(stringResource(Res.string.rclone_download_season, season))
            }
        }
        TextButton(onClick = { RcloneFolderDownloads.openSeries(SeriesDownloadRequest(title, metaId, null)) }) {
            Text(stringResource(Res.string.rclone_download_all))
        }
    }
}

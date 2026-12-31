package com.nuvio.app

import androidx.compose.runtime.Composable
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsScreen
import com.nuvio.app.features.fork.ForkNscHooks
import com.nuvio.app.navigation.DetailRoute
import com.nuvio.app.navigation.DownloadsRoute
import com.nuvio.app.navigation.DownloadsSettingsRoute
import com.nuvio.app.navigation.NuvioNavigator
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DownloadsDestination(
    route: DownloadsRoute,
    navController: NuvioNavigator,
    onOpenDownload: (DownloadItem) -> Unit,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    val downloadsSettingsTitle = stringResource(Res.string.compose_settings_root_downloads_title)
    DownloadsScreen(
        onBack = onBack,
        onOpenDownload = onOpenDownload,
        onOpenDetails = navController::openDownloadDetails,
        onOpenSettings = {
            navController.navigate(DownloadsSettingsRoute(downloadsSettingsTitle))
        },
    )
}

private fun NuvioNavigator.openDownloadDetails(item: DownloadItem) {
    if (ForkNscHooks.openSourceStream(item, this)) return // fork:streams:source-stream
    navigate(item.toDetailRoute())
}

/** Details opens on the downloaded episode (season and episode) so its source can be changed. */
internal fun DownloadItem.toDetailRoute(): DetailRoute = DetailRoute(
    type = parentMetaType,
    id = parentMetaId,
    title = title,
    initialSeasonNumber = seasonNumber.takeIf { episodeNumber != null },
    initialEpisodeNumber = episodeNumber.takeIf { seasonNumber != null },
)

package com.nuvio.app.fork

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.detail_tab_trailer
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.glass.ambientLiquidGlass
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.details.EpisodeRatingsVisibility
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.components.BatchDownloadDialog
import com.nuvio.app.features.details.components.DetailEpisodeRatingMap
import com.nuvio.app.features.details.components.DetailSecondaryAction
import com.nuvio.app.features.details.components.hasEpisodeRatingMap
import com.nuvio.app.features.details.components.EpisodeNavigatorState
import com.nuvio.app.features.details.components.detailEpisodeListItems
import com.nuvio.app.features.details.components.rememberEpisodeDownloadLookup
import com.nuvio.app.features.details.components.rememberEpisodeNavigatorState
import com.nuvio.app.features.downloads.BatchDownloadCoordinator
import com.nuvio.app.features.downloads.BatchQueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import com.nuvio.app.features.home.CompletedSeriesCandidate
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RcloneNotThis
import com.nuvio.app.features.rclone.RcloneSeriesDownloadRow
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_action_start_from_beginning
import nuvio.composeapp.generated.resources.details_download_action
import nuvio.composeapp.generated.resources.downloads_enqueue_queued_multiple
import nuvio.composeapp.generated.resources.season_download_no_source_found
import nuvio.composeapp.generated.resources.streams_open_external_player
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * Thin hooks for the streams / details / home area (O2). Upstream files call into this object and
 * nothing else; every call site carries a trailing `// fork:streams:<name>` marker, listed in
 * FORK-PATCHES-streams.md.
 */
internal object ForkStreamsHooks {
    // ---- fork:ui:glass - the glass look of 4.3.1 on the details action buttons (sx ambientLiquidGlass) ----
    @Composable
    internal fun glassActive(eligible: Boolean): Boolean =
        eligible && com.nuvio.app.core.ui.glass.isAmbientLiquidGlassActive()

    @Composable
    internal fun glassModifier(active: Boolean, shape: androidx.compose.ui.graphics.Shape, tintAlpha: Float): Modifier =
        if (active) {
            Modifier.ambientLiquidGlass(
                shape = shape,
                tint = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = tintAlpha),
                fallback = Color.Transparent,
            )
        } else {
            Modifier
        }

    internal fun glassColor(active: Boolean, normal: Color): Color = if (active) Color.Transparent else normal


    // ---- Details: episode navigator for the list episode style -------------------------------

    /** State the screen owns for the navigator list; built once by [rememberEpisodeListHost]. */
    internal class EpisodeListHost(
        val navigator: EpisodeNavigatorState,
        val listState: LazyListState,
        val leadingItemCount: Int,
        val stickyBackground: Color,
        val episodeDownloadFor: (MetaVideo) -> DownloadItem?,
    )

    @Composable
    fun rememberEpisodeListHost(
        metaId: String,
        listState: LazyListState,
        leadingItemCount: Int,
        stickyBackground: Color,
    ): EpisodeListHost {
        val navigator = rememberEpisodeNavigatorState(metaId)
        val downloadFor = rememberEpisodeDownloadLookup(metaId)
        return remember(navigator, listState, leadingItemCount, stickyBackground, downloadFor) {
            EpisodeListHost(navigator, listState, leadingItemCount, stickyBackground, downloadFor)
        }
    }

    /**
     * Emits the navigator version of the list episodes (season header, sticky search/go-to/sort bar,
     * highlighted jump). Returns how many lazy items it emitted, 0 when [host] is null so the caller
     * keeps upstream's list.
     */
    /**
     * `// fork:streams:rating-map` - the per-episode rating heat map under the episode list
     * (chrisk325 ae535226b). Emits nothing when the setting is off or fewer than two episodes
     * carry a rating.
     */
    fun LazyListScope.episodeRatingMapItem(
        meta: MetaDetails,
        episodeRatingsVisibility: EpisodeRatingsVisibility,
        enabled: Boolean,
        horizontalPadding: Dp,
        contentMaxWidth: Dp,
        isEpisodeWatched: (MetaVideo) -> Boolean,
        onEpisodeClick: (MetaVideo) -> Unit,
        onEpisodeLongPress: (MetaVideo) -> Unit,
    ) {
        if (!enabled || !episodeRatingsVisibility.showRatings || !meta.hasEpisodeRatingMap()) return
        item(key = "detail-rating-map") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding).padding(bottom = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().then(
                        if (contentMaxWidth == Dp.Unspecified) Modifier else Modifier.widthIn(max = contentMaxWidth),
                    ),
                ) {
                    DetailEpisodeRatingMap(
                        meta = meta,
                        episodeRatingsVisibility = episodeRatingsVisibility,
                        isEpisodeWatched = isEpisodeWatched,
                        onEpisodeClick = onEpisodeClick,
                        onEpisodeLongPress = onEpisodeLongPress,
                    )
                }
            }
        }
    }

    fun LazyListScope.episodeNavigatorList(
        host: EpisodeListHost?,
        firstItemIndex: Int,
        meta: MetaDetails,
        horizontalPadding: Dp,
        contentMaxWidth: Dp,
        preferredSeasonNumber: Int?,
        preferredEpisodeNumber: Int?,
        progressByVideoId: Map<String, WatchProgressEntry>,
        watchedKeys: Set<String>,
        episodeRatings: Map<Pair<Int, Int>, Double>,
        episodeRatingsVisibility: EpisodeRatingsVisibility,
        blurUnwatchedEpisodes: Boolean,
        onEpisodeClick: (MetaVideo) -> Unit,
        onEpisodeLongPress: (MetaVideo) -> Unit,
        onSeasonLongPress: (Int) -> Unit,
    ): Int {
        if (host == null) return 0
        return detailEpisodeListItems(
            meta = meta,
            navigator = host.navigator,
            listState = host.listState,
            firstItemIndex = host.leadingItemCount + firstItemIndex,
            horizontalPadding = horizontalPadding,
            contentMaxWidth = contentMaxWidth,
            stickyBackground = host.stickyBackground,
            preferredSeasonNumber = preferredSeasonNumber,
            preferredEpisodeNumber = preferredEpisodeNumber,
            progressByVideoId = progressByVideoId,
            watchedKeys = watchedKeys,
            episodeRatings = episodeRatings,
            episodeRatingsVisibility = episodeRatingsVisibility,
            blurUnwatchedEpisodes = blurUnwatchedEpisodes,
            onEpisodeClick = onEpisodeClick,
            onEpisodeLongPress = onEpisodeLongPress,
            onSeasonLongPress = onSeasonLongPress,
            episodeDownloadFor = host.episodeDownloadFor,
        )
    }

    // ---- Details: hero trailer start delay (Settings > Meta screen) --------------------------

    /** Runs [resolve] and holds the result back until [delaySeconds] have passed since the call. */
    suspend fun <T> withHeroTrailerDelay(delaySeconds: Int, resolve: suspend () -> T): T = coroutineScope {
        val wait = async { if (delaySeconds > 0) delay(delaySeconds * 1000L) }
        val result = resolve()
        wait.await()
        result
    }

    // ---- Details: rclone rows at the end of the page -----------------------------------------

    fun LazyListScope.rcloneDetailRows(meta: MetaDetails, season: Int?, horizontalPadding: Dp, isSeries: Boolean) {
        if (RcloneItemRef.isRcloneId(meta.id)) {
            item(key = "detail-rclone-not-this") {
                RcloneNotThis(meta = meta, modifier = Modifier.padding(horizontal = horizontalPadding))
            }
        }
        if (isSeries) {
            item(key = "detail-rclone-download-all") {
                RcloneSeriesDownloadRow(
                    title = meta.name,
                    metaId = meta.id,
                    season = season,
                    modifier = Modifier.padding(horizontal = horizontalPadding),
                )
            }
        }
    }

    // ---- Details: Download action (batch season download) ------------------------------------

    /** Read by DetailActions, provided once by MetaDetailsScreen so no parameter is threaded through the section builders. */
    val LocalDetailActions = compositionLocalOf<List<DetailSecondaryAction>> { emptyList() }

    /** Resume fraction (0..1) of what Play would continue; null draws no bar. */
    val LocalDetailPlayProgress = compositionLocalOf<Float?> { null }

    /** Thin resume bar along the bottom of the Play button. */
    @Composable
    fun PlayProgressBar(buttonHeight: Dp, enabled: Boolean) {
        val progress = LocalDetailPlayProgress.current
        if (!enabled || progress == null) return
        val barColor = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier.fillMaxWidth().height(buttonHeight),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxWidth().height(3.dp).background(barColor.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(barColor))
            }
        }
    }

    /** Extra entries for the details action menu; empty when the downloads setting hides the button. */
    @Composable
    fun detailExtraActions(
        meta: MetaDetails,
        season: Int?,
        onBeforeOpen: () -> Unit,
        onPlayFromStart: (() -> Unit)? = null,
        onPlayExternally: (() -> Unit)? = null,
        onTrailer: (() -> Unit)? = null,
    ): List<DetailSecondaryAction> {
        val show by remember {
            DownloadsSettingsRepository.ensureLoaded()
            DownloadsSettingsRepository.showDownloadButton
        }.collectAsStateWithLifecycle()
        val label = stringResource(Res.string.details_download_action)
        val icon = rememberVectorPainter(Icons.Rounded.Download)
        val startLabel = stringResource(Res.string.details_action_start_from_beginning)
        val startIcon = rememberVectorPainter(Icons.Rounded.Replay)
        val externalLabel = stringResource(Res.string.streams_open_external_player)
        val externalIcon = rememberVectorPainter(Icons.AutoMirrored.Rounded.OpenInNew)
        val trailerLabel = stringResource(Res.string.detail_tab_trailer)
        val trailerIcon = rememberVectorPainter(Icons.Rounded.PlayCircleOutline)
        return remember(show, meta, season, label, icon, onPlayFromStart != null, onPlayExternally != null, onTrailer != null) {
            buildList {
                onTrailer?.let { add(DetailSecondaryAction(label = trailerLabel, icon = trailerIcon, onClick = it)) }
                if (show) {
                    add(
                        DetailSecondaryAction(
                            label = label,
                            icon = icon,
                            onClick = {
                                onBeforeOpen()
                                val target = season
                                    ?: meta.videos.mapNotNull { it.season }.firstOrNull { it > 0 }
                                    ?: 1
                                BatchDownloadCoordinator.openPlan(meta = meta, season = target)
                            },
                        ),
                    )
                }
                onPlayFromStart?.let { add(DetailSecondaryAction(label = startLabel, icon = startIcon, onClick = it)) }
                onPlayExternally?.let { add(DetailSecondaryAction(label = externalLabel, icon = externalIcon, onClick = it)) }
            }
        }
    }

    /** The batch download plan dialog opened by [detailExtraActions]. */
    @Composable
    fun BatchDownloadHost(isEpisodeWatched: (MetaVideo) -> Boolean, scope: CoroutineScope) {
        val plan by BatchDownloadCoordinator.activePlan.collectAsStateWithLifecycle()
        plan?.let { active ->
            BatchDownloadDialog(
                plan = active,
                isEpisodeWatched = isEpisodeWatched,
                onDismissRequest = { BatchDownloadCoordinator.closePlan() },
                onConfirm = {
                    val message = when (BatchDownloadCoordinator.queuePlan()) {
                        BatchQueueResult.Queued -> Res.string.downloads_enqueue_queued_multiple
                        BatchQueueResult.NothingToQueue -> Res.string.season_download_no_source_found
                    }
                    scope.launch { NuvioToastController.show(getString(message)) }
                },
            )
        }
    }

    // ---- Home: Next Up with providers that report one show under several ids (Simkl anime) ----

    /** Keeps one seed per canonical show id (a multi-season anime reaches us under several ids). */
    fun List<CompletedSeriesCandidate>.distinctBySeedIdentity(
        canonicalSeedContentId: (String) -> String,
    ): List<CompletedSeriesCandidate> {
        if (size < 2) return this
        val canonicalIds = map { candidate -> canonicalSeedContentId(candidate.content.id) }
        if (indices.none { index -> this[index].content.id != canonicalIds[index] }) return this
        val keptGroups = mutableSetOf<String>()
        return filterIndexed { index, _ -> keptGroups.add(canonicalIds[index]) }
    }

    /** Drops a Next Up card whose series another card already owns under the canonical id. */
    fun dropNextUpItemsClaimedByOtherSeries(
        nextUpItemsBySeries: Map<String, Pair<Long, ContinueWatchingItem>>,
        canonicalSeedContentId: (String) -> String,
        seriesIdentityIds: (ContinueWatchingItem) -> List<String> = { emptyList() },
    ): Map<String, Pair<Long, ContinueWatchingItem>> {
        if (nextUpItemsBySeries.size < 2) return nextUpItemsBySeries
        val seriesByCanonical = nextUpItemsBySeries.keys.associateBy(canonicalSeedContentId)
        return nextUpItemsBySeries.filter { (contentId, pair) ->
            val videoId = pair.second.videoId
            val claimedByVideo = canonicalSeedContentId(videoId)
                .takeIf { canonical -> canonical != videoId }
                ?.let(seriesByCanonical::get)
            val claimedBySeries = seriesIdentityIds(pair.second).firstNotNullOfOrNull { identityId ->
                seriesByCanonical[canonicalSeedContentId(identityId)]?.takeIf { owner -> owner != contentId }
            }
            (claimedByVideo == null || claimedByVideo == contentId) && claimedBySeries == null
        }
    }
}

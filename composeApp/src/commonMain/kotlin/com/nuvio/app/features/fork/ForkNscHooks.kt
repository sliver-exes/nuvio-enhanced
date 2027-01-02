package com.nuvio.app.features.fork

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.ForkOwnSource
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLaunch
import com.nuvio.app.features.streams.StreamLaunchStore
import com.nuvio.app.features.streams.StreamsRepository
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.StreamRoute
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.provider_downloaded
import org.jetbrains.compose.resources.stringResource

internal object ForkNscHooks {
    /** The streams list reports the order of its rows here while it is built. */
    fun indexKeys(index: ForkKeyIndex, block: LazyListScope.() -> Unit): LazyListScope.() -> Unit = {
        index.reset()
        IndexingListScope(this, index).block()
    }

    /**
     * Wraps the stream tap: before the player opens, remember which tab and which stream it was,
     * so coming back lands on the same stream (the screen may rebuild its list meanwhile).
     */
    fun trackPlayed(
        videoId: String,
        onSelected: (StreamItem, Long?, Float?) -> Unit,
    ): (StreamItem, Long?, Float?) -> Unit = { stream, position, fraction ->
        ForkStreamFocus.request(
            StreamFocusRequest(
                videoId = videoId,
                streamKey = ForkStreamKeys.of(stream),
                addonId = stream.addonId,
                tabFilter = StreamsRepository.uiState.value.selectedFilter,
                armed = false,
            ),
        )
        onSelected(stream, position, fraction)
    }

    /** True while a request for [videoId] still has to be applied; the preferred-addon default stands aside. */
    fun holdsFocus(videoId: String): Boolean = ForkStreamFocus.has(videoId)

    /** Applies a pending [StreamFocusRequest]: the tab, then the scroll to the stream. Silent when it is not listed. */
    @Composable
    fun RestoreFocus(
        uiState: StreamsUiState,
        listState: LazyListState,
        index: ForkKeyIndex,
    ) {
        val request by ForkStreamFocus.pending.collectAsState()
        DisposableEffect(Unit) { onDispose { ForkStreamFocus.arm() } }
        LaunchedEffect(request, uiState.groups, uiState.selectedFilter, uiState.isAnyLoading) {
            val current = request?.takeIf { it.armed } ?: return@LaunchedEffect
            val plan = planFocus(current, uiState.groups, uiState.selectedFilter, uiState.isAnyLoading)
            if (plan.selectTab) {
                // The change of tab runs this effect again, with the new list built.
                StreamsRepository.selectFilter(plan.tab)
                return@LaunchedEffect
            }
            if (plan.waiting) return@LaunchedEffect
            val target = plan.target
            if (target != null) {
                // Two frames: the list's own scroll-to-top on a tab change has run by then.
                withFrameNanos { }
                withFrameNanos { }
                val row = index.indexFor(ForkStreamKeys.renderTail(target), target.addonId)
                if (row >= 0) listState.scrollToItem(row)
            }
            ForkStreamFocus.clear(current)
        }
    }

    /** A request that no screen took up must not leak into the next time these streams open. */
    fun clearFocus() = ForkStreamFocus.clear()

    /**
     * The live download figures for the streams of [videoId]. The holder itself never changes while the screen is
     * open: each card reads its own derived text (see [DownloadBadgeSource.textFor]) inside its own tag row, so a
     * tick recomposes only the rows whose text changed, never the whole streams screen.
     */
    @Composable
    fun rememberDownloadBadge(videoId: String): DownloadBadgeSource {
        // Driven by the once-a-second live map only: the repository itself emits far more often while a file comes in.
        val live = rememberDownloadLive()
        val texts = rememberLiveTexts()
        val downloaded = stringResource(Res.string.provider_downloaded)
        return remember(videoId, texts, downloaded) { DownloadBadgeSource(videoId, live, texts, downloaded) }
    }

    /**
     * Opens the streams of [item] on the stream it was downloaded from. False when the item keeps no source
     * stream, so the caller opens the details page as before.
     */
    fun openSourceStream(item: DownloadItem, navigator: NuvioNavigator): Boolean {
        if (ForkOwnSource.isLinkDownload(item)) return openLinkDownload(item, navigator) // fork:hotfix451
        val key = item.sourceStreamKey ?: return false
        if (item.status == DownloadStatus.Failed) return false
        ForkStreamFocus.request(
            StreamFocusRequest(
                videoId = item.videoId,
                streamKey = key,
                addonId = item.providerAddonId,
                tabFilter = item.providerAddonId,
            ),
        )
        val launchId = StreamLaunchStore.put(
            StreamLaunch(
                profileId = ProfileRepository.activeProfileId,
                type = item.contentType,
                videoId = item.videoId,
                parentMetaId = item.parentMetaId,
                parentMetaType = item.parentMetaType,
                title = item.title,
                logo = item.logo,
                poster = item.poster,
                background = item.background,
                seasonNumber = item.seasonNumber,
                episodeNumber = item.episodeNumber,
                episodeTitle = item.episodeTitle,
                episodeThumbnail = item.episodeThumbnail,
                manualSelection = true,
            ),
        )
        navigator.navigate(StreamRoute(launchId = launchId, title = item.title))
        return true
    }

    /**
     * fork:hotfix451: a direct-link download opens the streams of the title its name matched (the addons' streams, its
     * own rows on top), or, with no match, its own page with its rows instead of "No streams found".
     */
    private fun openLinkDownload(item: DownloadItem, navigator: NuvioNavigator): Boolean {
        val target = ForkOwnSource.target(item)
        val launchId = StreamLaunchStore.put(
            StreamLaunch(
                profileId = ProfileRepository.activeProfileId,
                type = target.type,
                videoId = target.videoId,
                parentMetaId = target.metaId,
                parentMetaType = target.type,
                title = target.title,
                logo = item.logo,
                poster = item.poster,
                background = item.background,
                seasonNumber = target.season,
                episodeNumber = target.episode,
                manualSelection = true,
            ),
        )
        navigator.navigate(StreamRoute(launchId = launchId, title = target.title))
        return true
    }
}

/**
 * Stream key to "finished?" for the downloads of [videoId] that are running (false) or done (true).
 * Pure, so a test can run it. A finished copy wins over a running one of the same stream.
 */
internal fun downloadBadges(items: List<DownloadItem>, videoId: String): Map<String, Boolean> {
    val result = HashMap<String, Boolean>()
    items.forEach { item ->
        val key = item.sourceStreamKey ?: return@forEach
        if (item.videoId != videoId || item.status == DownloadStatus.Failed) return@forEach
        val done = item.status == DownloadStatus.Completed
        result[key] = (result[key] == true) || done
    }
    return result
}

/**
 * Stream key to the download its badge shows, for [videoId]: a running one first, else a finished one, else the
 * newest failed one. Pure, so a test can run it.
 */
internal fun downloadBadgeItems(items: List<DownloadItem>, videoId: String): Map<String, DownloadItem> {
    fun rank(item: DownloadItem): Int = when {
        item.status.isOngoing() -> 3
        item.status == DownloadStatus.Completed -> 2
        else -> 1
    }
    val result = HashMap<String, DownloadItem>()
    items.forEach { item ->
        val key = item.sourceStreamKey ?: return@forEach
        if (item.videoId != videoId) return@forEach
        val current = result[key]
        if (current == null || rank(item) > rank(current) ||
            (rank(item) == rank(current) && item.updatedAtEpochMs > current.updatedAtEpochMs)
        ) {
            result[key] = item
        }
    }
    return result
}

/** A stream row's tag text for its download, from the shared once-a-second figures. */
internal class DownloadBadgeSource(
    private val videoId: String,
    private val live: State<Map<String, DownloadLive>>,
    private val texts: LiveTexts,
    private val downloaded: String,
    private val items: () -> List<DownloadItem> = { DownloadsRepository.uiState.value.items },
) {
    private val picked = derivedStateOf {
        live.value // the tick that invalidates this
        downloadBadgeItems(items(), videoId)
    }

    /** Pure read for one row: call it inside `derivedStateOf` so only a changed text recomposes that row. */
    fun textFor(stream: StreamItem): String? {
        val item = picked.value[ForkStreamKeys.of(stream)] ?: return null
        val figures = live.value[item.id] ?: liveOf(item, null)
        return if (figures.phase == LivePhase.Done) downloaded else formatLive(figures, texts)
    }
}
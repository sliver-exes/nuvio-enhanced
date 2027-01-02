package com.nuvio.app.features.rclone

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.cloudlib_b_add_library
import nuvio.composeapp.generated.resources.cloudlib_b_download
import nuvio.composeapp.generated.resources.cloudlib_b_remove_library
import nuvio.composeapp.generated.resources.downloads_action_select
import nuvio.composeapp.generated.resources.episode_mark_unwatched
import nuvio.composeapp.generated.resources.episode_mark_watched
import org.jetbrains.compose.resources.stringResource

/** One more row of the card menu, added by the caller (Part C passes its folder items: Play all, Shuffle, Mark as, Exclude). */
internal class RcloneCardMenuItem(
    val icon: ImageVector?,
    val title: String,
    val selected: Boolean = false,
    val onClick: () -> Unit,
)

/** The rows [RcloneCardMenu] can offer for a card, in menu order. */
internal enum class CardMenuAction { AddToLibrary, RemoveFromLibrary, MarkWatched, MarkUnwatched, Download, Select }

/**
 * What the menu does. The default is [DefaultRcloneCardActionsHost]; tests pass a fake. [select] is null where the screen
 * has no selection mode (Library > Cloud): the Select row is then not offered.
 */
internal interface RcloneCardActionsHost {
    fun isInLibrary(card: CloudCard): Boolean
    fun isWatched(card: CloudCard): Boolean
    fun addToLibrary(card: CloudCard)
    fun removeFromLibrary(card: CloudCard)
    fun markWatched(card: CloudCard): CloudMarkResult
    fun markUnwatched(card: CloudCard): CloudMarkResult
    fun download(card: CloudCard)
    val select: ((CloudCard) -> Unit)?
}

/** The store calls behind the menu: [RcloneCloudActions] in the app, a recording fake in tests. */
internal interface CloudActionsPort {
    fun isInLibrary(card: CloudCard): Boolean
    fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta?)
    fun removeFromLibrary(card: CloudCard)
    fun markWatched(card: CloudCard): CloudMarkResult
    fun markUnwatched(card: CloudCard): CloudMarkResult
}

internal object RcloneCloudActionsPort : CloudActionsPort {
    override fun isInLibrary(card: CloudCard) = RcloneCloudActions.isInLibrary(card)
    override fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta?) = RcloneCloudActions.addToLibrary(card, meta)
    override fun removeFromLibrary(card: CloudCard) = RcloneCloudActions.removeFromLibrary(card)
    override fun markWatched(card: CloudCard) = RcloneCloudActions.markWatched(card)
    override fun markUnwatched(card: CloudCard) = RcloneCloudActions.markUnwatched(card)
}

/** What "Download" starts for a card. Pure; [RcloneCardDownload.start] opens the matching confirm sheet. */
internal sealed interface CloudDownloadTarget {
    /** One movie file. */
    class Files(val remote: String, val hits: List<IndexHit>) : CloudDownloadTarget

    /** A folder and everything under it (a Folder card, or a series that is one folder). */
    class Folder(val remote: String, val folder: String) : CloudDownloadTarget

    /** The episodes of a series made of files of one title. */
    class Series(val request: SeriesDownloadRequest) : CloudDownloadTarget

    /** Nothing to download (a Movie card without its file row). */
    data object None : CloudDownloadTarget
}

internal fun cloudDownloadTarget(card: CloudCard): CloudDownloadTarget = when (card.kind) {
    CloudCardKind.Movie -> card.anchor?.let { CloudDownloadTarget.Files(card.remote, listOf(it)) } ?: CloudDownloadTarget.None
    CloudCardKind.Folder -> CloudDownloadTarget.Folder(card.remote, card.path)
    CloudCardKind.Series -> {
        val folder = RcloneItemRef.parse(card.id)?.let(RclonePlaylistRefs::parse) as? RclonePlaylistRef.Folder
        if (folder != null) {
            CloudDownloadTarget.Folder(folder.remote, folder.folder)
        } else {
            CloudDownloadTarget.Series(SeriesDownloadRequest(card.title, null, null))
        }
    }
}

internal object RcloneCardDownload {
    fun start(target: CloudDownloadTarget) {
        when (target) {
            is CloudDownloadTarget.Files -> RcloneFolderDownloads.openSelected(target.remote, target.hits)
            is CloudDownloadTarget.Folder -> RcloneFolderDownloads.open(target.remote, target.folder)
            is CloudDownloadTarget.Series -> RcloneFolderDownloads.openSeries(target.request)
            CloudDownloadTarget.None -> Unit
        }
    }
}

internal class DefaultRcloneCardActionsHost(
    private val port: CloudActionsPort,
    private val watchedOf: (CloudCard) -> Boolean,
    private val metaOf: (String) -> StoredOfflineMeta?,
    private val downloader: (CloudDownloadTarget) -> Unit,
    override val select: ((CloudCard) -> Unit)? = null,
) : RcloneCardActionsHost {
    override fun isInLibrary(card: CloudCard) = port.isInLibrary(card)
    override fun isWatched(card: CloudCard) = watchedOf(card)
    override fun addToLibrary(card: CloudCard) = port.addToLibrary(card, metaOf(card.id))
    override fun removeFromLibrary(card: CloudCard) = port.removeFromLibrary(card)
    override fun markWatched(card: CloudCard) = port.markWatched(card)
    override fun markUnwatched(card: CloudCard) = port.markUnwatched(card)
    override fun download(card: CloudCard) = downloader(cloudDownloadTarget(card))
}

/** The pure part of the menu: which rows a card gets, and what a row does. */
internal object RcloneCardMenuLogic {
    fun actions(card: CloudCard, host: RcloneCardActionsHost): List<CardMenuAction> = buildList {
        add(if (host.isInLibrary(card)) CardMenuAction.RemoveFromLibrary else CardMenuAction.AddToLibrary)
        if (card.supportsWatched) {
            add(if (host.isWatched(card)) CardMenuAction.MarkUnwatched else CardMenuAction.MarkWatched)
        }
        if (cloudDownloadTarget(card) != CloudDownloadTarget.None) add(CardMenuAction.Download)
        if (host.select != null) add(CardMenuAction.Select)
    }

    fun perform(action: CardMenuAction, card: CloudCard, host: RcloneCardActionsHost) {
        when (action) {
            CardMenuAction.AddToLibrary -> host.addToLibrary(card)
            CardMenuAction.RemoveFromLibrary -> host.removeFromLibrary(card)
            CardMenuAction.MarkWatched -> host.markWatched(card)
            CardMenuAction.MarkUnwatched -> host.markUnwatched(card)
            CardMenuAction.Download -> host.download(card)
            CardMenuAction.Select -> host.select?.invoke(card)
        }
    }
}

/** The two stores watched state is read from, as [rememberCloudWatchLookup] reads them. */
internal class CloudWatchState(val entries: List<WatchProgressEntry>, val watchedKeys: Set<String>) {
    private val index: WatchEntryIndex by lazy(LazyThreadSafetyMode.NONE) { WatchEntryIndex(entries) }

    fun isWatched(card: CloudCard): Boolean = RcloneCloudActions.isWatched(card, entries, watchedKeys, index)
}

@Composable
internal fun rememberCloudWatchState(): CloudWatchState {
    val progress by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watched by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    return remember(progress.entries, watched.watchedKeys) { CloudWatchState(progress.entries, watched.watchedKeys) }
}

/** The host both cloud screens use. [onSelect] null hides the Select row. */
@Composable
internal fun rememberRcloneCardActionsHost(onSelect: ((CloudCard) -> Unit)? = null): RcloneCardActionsHost {
    val watch = rememberCloudWatchState()
    return remember(watch, onSelect) {
        DefaultRcloneCardActionsHost(
            port = RcloneCloudActionsPort,
            watchedOf = watch::isWatched,
            metaOf = { id -> RcloneMetaStore[id] },
            downloader = RcloneCardDownload::start,
            select = onSelect,
        )
    }
}

/**
 * The long-press sheet of a cloud card: Add to / Remove from library, Mark watched / unwatched, Download, Select, then
 * the caller's [extraItems] under a divider. The rows' state is read when the sheet opens. Host the download confirm
 * sheet ([RcloneFolderDownloadHost]) on the same screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RcloneCardMenu(
    card: CloudCard,
    onDismiss: () -> Unit,
    host: RcloneCardActionsHost,
    modifier: Modifier = Modifier,
    extraItems: List<RcloneCardMenuItem> = emptyList(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val actions = remember(card) { RcloneCardMenuLogic.actions(card, host) }
    val close: () -> Unit = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) } }

    NuvioModalBottomSheet(onDismissRequest = close, sheetState = sheetState, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            NuvioBottomSheetDivider()
            for (action in actions) {
                NuvioBottomSheetActionRow(
                    icon = action.icon(),
                    title = action.title(),
                    onClick = {
                        RcloneCardMenuLogic.perform(action, card, host)
                        close()
                    },
                )
            }
            if (extraItems.isNotEmpty()) {
                NuvioBottomSheetDivider()
                for (extra in extraItems) {
                    NuvioBottomSheetActionRow(
                        icon = extra.icon,
                        title = extra.title,
                        selected = extra.selected,
                        onClick = {
                            extra.onClick()
                            close()
                        },
                    )
                }
            }
        }
    }
}

private fun CardMenuAction.icon(): ImageVector = when (this) {
    CardMenuAction.AddToLibrary -> Icons.Rounded.CollectionsBookmark
    CardMenuAction.RemoveFromLibrary -> Icons.Rounded.DeleteOutline
    CardMenuAction.MarkWatched -> Icons.Rounded.Visibility
    CardMenuAction.MarkUnwatched -> Icons.Rounded.VisibilityOff
    CardMenuAction.Download -> Icons.Rounded.Download
    CardMenuAction.Select -> Icons.Rounded.Checklist
}

@Composable
private fun CardMenuAction.title(): String = when (this) {
    CardMenuAction.AddToLibrary -> stringResource(Res.string.cloudlib_b_add_library)
    CardMenuAction.RemoveFromLibrary -> stringResource(Res.string.cloudlib_b_remove_library)
    CardMenuAction.MarkWatched -> stringResource(Res.string.episode_mark_watched)
    CardMenuAction.MarkUnwatched -> stringResource(Res.string.episode_mark_unwatched)
    CardMenuAction.Download -> stringResource(Res.string.cloudlib_b_download)
    CardMenuAction.Select -> stringResource(Res.string.downloads_action_select)
}

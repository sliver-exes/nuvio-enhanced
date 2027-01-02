package com.nuvio.app.features.library

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.deeplink.AppDeepLinkRepository
import com.nuvio.app.core.deeplink.buildDownloadsDeepLinkUrl
import com.nuvio.app.features.downloads.DownloadDeleteConfirmation
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsQueueDialog
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsUiState
import com.nuvio.app.features.downloads.OfflineMetadataRepository
import com.nuvio.app.features.downloads.rememberOpenDownloadsFolder
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_show_active_queued
import org.jetbrains.compose.resources.stringResource

/*
 * Library > Downloaded: the titles with downloads, shown through the same sections, filters and grid as Saved.
 * LibraryScreen asks [rememberDownloadedTab] (via ForkLibraryHooks) for a state that stands in for the library state
 * while the tab is on, so the upstream saved flow renders it unchanged.
 */
/** The download behind a browser card: the finished file if there is one, else the newest still-listed record. */
internal fun browserDownloadFor(downloads: List<DownloadItem>, contentId: String): DownloadItem? {
    val matching = downloads.filter { it.parentMetaId == contentId }
    return matching.firstOrNull { it.status == DownloadStatus.Completed }
        ?: matching.maxByOrNull { it.updatedAtEpochMs }
}

internal class DownloadedTab(
    val active: Boolean,
    /** The library state the screen reads: the real one, or (Downloaded) one holding the downloaded titles. */
    val uiState: LibraryUiState,
    private val downloads: DownloadsUiState,
    private val onOpenDownload: ((DownloadItem) -> Unit)?,
    private val showQueue: MutableState<Boolean>,
    private val pendingDeletion: MutableState<List<String>?>,
) {
    /**
     * A browser download has no catalogue page to open: a finished file plays like a row of the Downloads list,
     * an unfinished one opens that list.
     */
    fun posterClick(base: ((LibraryItem) -> Unit)?): ((LibraryItem) -> Unit)? {
        if (!active) return base
        return { item ->
            val browserFile = if (item.id.startsWith(BROWSER_DOWNLOAD_ID_PREFIX)) browserDownloadFor(downloads.items, item.id) else null
            when {
                browserFile != null && onOpenDownload != null -> onOpenDownload.invoke(browserFile)
                // Still running, paused, queued or failed: there is no catalogue page behind this id, so the
                // Downloads screen (whose details open the link download's own page) is the place to open.
                item.id.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) && downloads.items.any { it.parentMetaId == item.id } ->
                    AppDeepLinkRepository.handleUrl(buildDownloadsDeepLinkUrl())
                // Its id is not in any catalogue: the details page would only fail to load.
                item.id.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) -> Unit
                else -> base?.invoke(item)
            }
        }
    }

    /** Long press on a downloaded title asks to delete its downloads. */
    fun posterLongClick(base: ((LibraryItem, LibrarySection) -> Unit)?): ((LibraryItem, LibrarySection) -> Unit)? {
        if (!active) return base
        return { item, _ ->
            val matching = downloads.items.filter { it.contentId == item.id }
            if (matching.isNotEmpty()) pendingDeletion.value = matching.map { it.id }
        }
    }

    val activeDownloadItemFor: ((LibraryItem) -> ActiveDownloadCard?)?
        get() = if (active) { item -> activeDownloadShelfItem(item, downloads.items) } else null

    fun togglePause(card: ActiveDownloadCard) {
        val movie = card.movieDownload
        if (movie != null) DownloadsRepository.togglePause(movie.id) else DownloadsRepository.toggleShowPause(card.contentId)
    }

    /** Header buttons of the tab: the downloads folder, and the active / queued list while something is downloading. */
    @Composable
    fun headerActions(): List<LibraryHeaderAction> {
        if (!active) return emptyList()
        val folderLabel = stringResource(Res.string.downloads_open_directory)
        val queueLabel = stringResource(Res.string.downloads_show_active_queued)
        val openFolder = rememberOpenDownloadsFolder()
        return buildList {
            add(LibraryHeaderAction("folder", folderLabel, Icons.Rounded.Folder, openFolder))
            if (downloads.activeItems.isNotEmpty()) {
                add(LibraryHeaderAction("queue", queueLabel, Icons.Rounded.Schedule) { showQueue.value = true })
            }
        }
    }

    @Composable
    fun Dialogs() {
        if (showQueue.value) {
            DownloadsQueueDialog(onDismissRequest = { showQueue.value = false }, onOpenDownload = onOpenDownload)
        }
        val ids = pendingDeletion.value
        if (!ids.isNullOrEmpty()) {
            DownloadDeleteConfirmation(
                count = ids.size,
                onConfirm = {
                    DownloadsRepository.cancelDownloads(ids)
                    pendingDeletion.value = null
                },
                onDismiss = { pendingDeletion.value = null },
            )
        }
    }
}

@Composable
internal fun rememberDownloadedTab(
    mode: LibraryViewMode,
    raw: LibraryUiState,
    onOpenDownload: ((DownloadItem) -> Unit)?,
): DownloadedTab {
    val downloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val offlineMetaRevision by OfflineMetadataRepository.revision.collectAsStateWithLifecycle()
    val showQueue = rememberSaveable { mutableStateOf(false) }
    val pendingDeletion = remember { mutableStateOf<List<String>?>(null) }
    val active = mode == LibraryViewMode.Downloaded
    val uiState = if (!active) {
        raw
    } else {
        val sections = remember(raw.sections, raw.items, downloads.items, offlineMetaRevision) {
            buildDownloadedSections(
                savedSections = raw.sections,
                savedItems = raw.items,
                downloadItems = downloads.items,
                offlineMetadataFor = DownloadsRepository::getOfflineMetadata,
            )
        }
        remember(raw, sections) {
            raw.copy(
                items = sections.flatMap { it.items }.distinctBy { "${it.type.lowercase()}:${it.id}" },
                sections = sections,
                isLoaded = true,
                isLoading = false,
                errorMessage = null,
            )
        }
    }
    return remember(active, uiState, downloads, onOpenDownload) {
        DownloadedTab(active, uiState, downloads, onOpenDownload, showQueue, pendingDeletion)
    }
}

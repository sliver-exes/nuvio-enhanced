package com.nuvio.app.features.library

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.poster.withCustomPosterUrl
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.PosterGridRow

/*
 * The fork's poster rows for the Downloaded and Cloud grids. Upstream's libraryVerticalContent (LibrarySavedContent.kt)
 * stays as it is; this overload takes the extra inputs the fork grids need and shares the same rows, key and look:
 * release line under a card (releaseInfoFor), a filling poster for an active download, and ticked / dimmed cards.
 * Callers pick it by passing releaseInfoFor.
 */
internal fun LazyListScope.libraryVerticalContent(
    projection: LibraryVerticalProjection,
    columns: Int,
    releaseInfoFor: (LibraryItem) -> String,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    posterPattern: String,
    onPosterClick: ((LibraryItem) -> Unit)?,
    onPosterLongClick: ((LibraryItem, LibrarySection) -> Unit)?,
    activeDownloadItemFor: ((LibraryItem) -> ActiveDownloadCard?)? = null,
    onActiveDownloadTogglePause: ((ActiveDownloadCard) -> Unit)? = null,
    selectedIds: Set<String> = emptySet(),
    dimmedIds: Set<String> = emptySet(),
) {
    items(
        items = projection.entries.chunked(columns),
        key = { rowEntries ->
            val firstEntry = rowEntries.first()
            "library-vertical:${firstEntry.item.type}:${firstEntry.item.id}"
        },
        contentType = { "library_poster_row" },
    ) { rowEntries ->
        // Not remembered: whether a row has an active download changes as downloads progress,
        // while the row's entries stay the same.
        val activeDownloads = rowEntries.map { activeDownloadItemFor?.invoke(it.item) }
        val resolvedItems = remember(rowEntries, posterPattern, releaseInfoFor) {
            rowEntries.map { entry -> entry.item.toPosterPreview(releaseInfoFor, posterPattern) }
        }
        CompositionLocalProvider(LocalLibraryMembershipLookup provides LibraryMembershipLookup.NONE) {
            PosterGridRow(
                items = resolvedItems,
                columns = columns,
                modifier = libraryContentTransitionModifier().padding(horizontal = 16.dp),
                watchedKeys = watchedKeys,
                fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                selectedIds = selectedIds,
                dimmedIds = dimmedIds,
                onPosterClick = onPosterClick?.let { callback ->
                    { preview -> rowEntries.findForkEntry(preview)?.item?.let(callback) }
                },
                onPosterLongClick = onPosterLongClick?.let { callback ->
                    { preview -> rowEntries.findForkEntry(preview)?.let { entry -> callback(entry.item, entry.section) } }
                },
                cellOverride = { index, cellModifier ->
                    activeDownloads[index]?.let { download ->
                        @androidx.compose.runtime.Composable {
                            ActiveDownloadPosterCard(
                                item = download,
                                posterPattern = posterPattern,
                                onClick = { onPosterClick?.invoke(rowEntries[index].item) },
                                onTogglePause = onActiveDownloadTogglePause?.let { callback -> { callback(download) } },
                                modifier = cellModifier,
                                fillMaxWidth = true,
                            )
                        }
                    }
                },
            )
        }
    }
}

private fun List<LibraryVerticalEntry>.findForkEntry(preview: MetaPreview): LibraryVerticalEntry? =
    firstOrNull { entry -> entry.item.id == preview.id && entry.item.type == preview.type }

/** The poster preview for [this] item, with its release info and the user's custom poster pattern. */
internal fun LibraryItem.toPosterPreview(
    releaseInfoFor: (LibraryItem) -> String,
    posterPattern: String,
): MetaPreview = toMetaPreview()
    .copy(releaseInfo = releaseInfoFor(this))
    .let { if (posterPattern.isNotBlank()) it.withCustomPosterUrl(posterPattern) else it }

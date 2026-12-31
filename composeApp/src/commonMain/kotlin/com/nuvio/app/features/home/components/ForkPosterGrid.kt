package com.nuvio.app.features.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioPosterReleaseBadge
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.rclone.RcloneArchiveRows
import com.nuvio.app.features.rclone.RcloneCloudIds
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RclonePaths

/*
 * Fork additions to the poster grid (area O3). PosterGrid.kt calls these on one line each, marked
 * `// fork:library:poster-grid`; nothing else of the fork lives in that file.
 */

/** Columns of a poster grid: the window decides in landscape (6 on a phone, 7 on a tablet), the width in portrait. */
@Composable
internal fun rememberPosterGridColumnCount(availableWidth: Dp): Int {
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return remember(availableWidth, windowSize, density) {
        val windowWidth = with(density) { windowSize.width.toDp() }
        val windowHeight = with(density) { windowSize.height.toDp() }
        when {
            windowWidth <= windowHeight -> posterGridColumnCountForWidth(availableWidth)
            minOf(windowWidth, windowHeight) >= 600.dp -> 7
            else -> 6
        }
    }
}

/**
 * The glyph a poster card shows when it has no artwork: the cloud cards' (folder, archive, series, film), and a film
 * for a download started from the in-app browser. Null for a title that should keep its plain look.
 */
internal fun posterPlaceholderGlyph(item: MetaPreview): ImageVector? = when {
    RcloneItemRef.isRcloneId(item.id) -> when {
        RcloneCloudIds.isFolderId(item.id) -> Icons.Rounded.Folder
        RcloneItemRef.parse(item.id)?.let { RcloneArchiveRows.isArchive(RclonePaths.name(it.path)) } == true -> Icons.Rounded.FolderZip
        item.type == "series" -> Icons.Rounded.Tv
        else -> Icons.Rounded.Movie
    }
    item.id.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) -> Icons.Rounded.Movie
    else -> null
}

/** The row cell [override] draws instead of the plain tile (an active download), or null for the plain tile. */
@Composable
internal fun forkPosterGridCell(
    override: (@Composable (index: Int, modifier: Modifier) -> (@Composable () -> Unit)?)?,
    index: Int,
    modifier: Modifier,
): (@Composable () -> Unit)? = override?.invoke(index, modifier)

internal fun forkPosterGridDim(modifier: Modifier, dimmed: Boolean): Modifier =
    if (dimmed) modifier.alpha(0.45f) else modifier

/** Inside the poster box: the placeholder glyph, the selection tick and the release badge. */
@Composable
internal fun BoxScope.ForkPosterGridDecor(item: MetaPreview, isSelected: Boolean) {
    if (item.poster == null) {
        // A card without artwork (cloud folder, unmatched film, browser download) is never blank: a glyph stands in.
        posterPlaceholderGlyph(item)?.let { glyph ->
            Icon(
                imageVector = glyph,
                contentDescription = null,
                modifier = Modifier.align(Alignment.Center).fillMaxWidth(0.4f).aspectRatio(1f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (isSelected) {
        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimary)
        }
    }
    NuvioPosterReleaseBadge(text = item.releaseBadgeText())
}

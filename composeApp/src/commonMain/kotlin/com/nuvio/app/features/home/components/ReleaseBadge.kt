package com.nuvio.app.features.home.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.nuvio.app.core.format.badgeText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.releaseLabel
import com.nuvio.app.features.watchprogress.CurrentDateProvider

/** Poster badge text for a preview, or null when the title is already out or has no release info. */
@Composable
internal fun MetaPreview.releaseBadgeText(): String? {
    val today = remember { CurrentDateProvider.todayIsoDate() }
    return releaseLabel(today).badgeText()
}

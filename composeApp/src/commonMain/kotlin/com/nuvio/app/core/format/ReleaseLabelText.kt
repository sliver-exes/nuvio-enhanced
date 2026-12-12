package com.nuvio.app.core.format

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.release_badge_coming_soon
import nuvio.composeapp.generated.resources.release_not_announced
import nuvio.composeapp.generated.resources.release_upcoming
import org.jetbrains.compose.resources.stringResource

/**
 * Text for the details meta row. Returns null when the caller should keep its own
 * year-based fallback (released titles that only have a year or month, or no information).
 */
@Composable
fun ReleaseLabel.detailText(): String? {
    val localeTag = Locale.current.toLanguageTag()
    return when (this) {
        is ReleaseLabel.Released -> date.takeIf { it.isFullDate }?.format(localeTag)
        is ReleaseLabel.Upcoming -> stringResource(Res.string.release_upcoming, date.format(localeTag))
        is ReleaseLabel.Announced ->
            if (year != null) stringResource(Res.string.release_upcoming, year.toString())
            else stringResource(Res.string.release_not_announced)
        ReleaseLabel.Unknown -> null
    }
}

/** Short text for poster badges; only titles that are not out yet get one. */
@Composable
fun ReleaseLabel.badgeText(): String? {
    val localeTag = Locale.current.toLanguageTag()
    return when (this) {
        is ReleaseLabel.Upcoming -> date.formatMonthYear(localeTag)
        is ReleaseLabel.Announced ->
            year?.toString() ?: stringResource(Res.string.release_badge_coming_soon)
        is ReleaseLabel.Released, ReleaseLabel.Unknown -> null
    }
}

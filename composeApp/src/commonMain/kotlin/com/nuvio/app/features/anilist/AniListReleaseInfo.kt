package com.nuvio.app.features.anilist

import com.nuvio.app.core.format.ReleaseDate
import com.nuvio.app.core.format.isUnreleasedStatus
import com.nuvio.app.core.format.parseReleaseDate
import com.nuvio.app.features.details.MetaDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** The AniList start date as a [ReleaseDate]; a day without a month is dropped, a year alone is kept. */
internal fun AniListFuzzyDate.toReleaseDate(): ReleaseDate? {
    val year = year?.takeIf { it in 1000..9999 } ?: return null
    val month = month?.takeIf { it in 1..12 } ?: return ReleaseDate(year)
    val day = day?.takeIf { it in 1..31 } ?: return ReleaseDate(year, month)
    return ReleaseDate(year, month, day)
}

internal fun AniListMedia.startReleaseDate(): ReleaseDate? = startDate?.toReleaseDate()

/**
 * Fills the release data a title page is missing from AniList. Never replaces a full date and never
 * contradicts the year an addon or TMDB already gave; only adds precision (year -> month -> day).
 *
 * The status is filled when empty. An AniList `NOT_YET_RELEASED` also replaces an addon status that
 * does not already say "unreleased", because a title that has not started airing is not "ongoing".
 */
internal fun MetaDetails.withAniListRelease(media: AniListMedia): MetaDetails {
    val anilistDate = media.startReleaseDate()
    val existing = listOf(released, releaseInfo)
        .mapNotNull(::parseReleaseDate)
        .maxByOrNull(ReleaseDate::precision)

    val fillDate = anilistDate != null && (
        existing == null ||
            (existing.precision < anilistDate.precision && existing.year == anilistDate.year)
        )
    val anilistStatus = media.status?.trim()?.takeIf(String::isNotEmpty)
    val fillStatus = anilistStatus != null && (
        status.isNullOrBlank() ||
            (isUnreleasedStatus(anilistStatus) && !isUnreleasedStatus(status))
        )

    if (!fillDate && !fillStatus) return this
    return copy(
        released = if (fillDate) anilistDate!!.toIsoString() else released,
        releaseInfo = if (fillDate && releaseInfo.isNullOrBlank()) anilistDate!!.year.toString() else releaseInfo,
        status = if (fillStatus) anilistStatus else status,
    )
}

/**
 * Starts [find] right away so it overlaps other enrichment work. The [timeoutMs] budget runs from
 * launch, not from the await. Failures and timeouts complete with null; cancellation still propagates.
 */
internal fun CoroutineScope.launchAniListRelease(
    timeoutMs: Long,
    find: suspend () -> AniListMedia?,
): Deferred<AniListMedia?> = async {
    try {
        withTimeoutOrNull(timeoutMs) { find() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

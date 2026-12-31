package com.nuvio.app.fork

import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** An upcoming episode of a title the user follows, as the profile insights page lists it. */
internal data class ForkUpcomingEpisode(
    val key: String,
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val subtitle: String,
    val dateIso: String,
    val imageUrl: String?,
)

/**
 * Area O5 hooks (downloads, addons, plugins, settings pages). Upstream files call these in one line each;
 * the map is docs/FORK-PATCHES.md (FORK-PATCHES-services.md). The old library release schedule is gone upstream
 * (features/calendar replaced it), so the profile insights read the calendar instead.
 */
internal object ForkServicesHooks {
    /** Episodes releasing within [days] days from today, from the calendar snapshot. */
    fun upcomingEpisodes(days: Int): Flow<List<ForkUpcomingEpisode>> =
        CalendarRepository.series.map { series ->
            val today = runCatching { LocalDate.parse(CurrentDateProvider.todayIsoDate()) }.getOrNull()
                ?: return@map emptyList()
            val last = today.plus(DatePeriod(days = days)).toString()
            val first = today.toString()
            series.flatMap { it.upcoming(first, last) }.sortedBy { it.dateIso }
        }

    /** Makes the next calendar read reload every title (replaces forceRefreshLibraryReleaseSchedule). */
    suspend fun refreshCalendar() {
        CalendarRepository.expireAll()
        CalendarRepository.refresh()
    }

    /** Drops cached release dates (replaces clearLibraryReleaseScheduleCache). */
    suspend fun clearCalendarCache() {
        CalendarRepository.expireAll()
    }

    private fun CalendarSeries.upcoming(first: String, last: String): List<ForkUpcomingEpisode> =
        episodes.filter { it.released.take(10) in first..last }.map { episode ->
            ForkUpcomingEpisode(
                key = "$contentType:$contentId:${episode.videoId}",
                contentId = contentId,
                contentType = contentType,
                name = name,
                poster = poster,
                subtitle = "S${episode.season}E${episode.episode}",
                dateIso = episode.released.take(10),
                imageUrl = episode.thumbnail ?: background,
            )
        }
}

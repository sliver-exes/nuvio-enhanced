package com.nuvio.app.core.format

import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import com.nuvio.app.core.time.parseIsoCalendarDate

/** A release date that may only be known down to the year or the month. */
data class ReleaseDate(
    val year: Int,
    val month: Int? = null,
    val day: Int? = null,
) {
    val isFullDate: Boolean get() = month != null && day != null

    /** `yyyy-MM-dd` for full dates, `null` otherwise. */
    fun toIsoDateOrNull(): String? =
        if (month != null && day != null) "${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}" else null

    /** `yyyy`, `yyyy-MM` or `yyyy-MM-dd`, matching how much is known. Round-trips through [parseReleaseDate]. */
    fun toIsoString(): String = when {
        month == null -> pad(year, 4)
        day == null -> "${pad(year, 4)}-${pad(month, 2)}"
        else -> "${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}"
    }

    /** 0 for a bare year, 1 with a month, 2 for a full date. */
    val precision: Int get() = if (month == null) 0 else if (day == null) 1 else 2

    internal fun compareToDay(today: ReleaseDate): Int {
        year.compareTo(today.year).takeIf { it != 0 }?.let { return it }
        if (month == null) return 0
        month.compareTo(today.month ?: 1).takeIf { it != 0 }?.let { return it }
        if (day == null) return 0
        return day.compareTo(today.day ?: 1)
    }
}

/** What the UI should say about when a title comes out. */
sealed interface ReleaseLabel {
    /** The title is out. [date] may be year-only when the provider gave no more. */
    data class Released(val date: ReleaseDate) : ReleaseLabel

    /** The title has a known date in the future. */
    data class Upcoming(val date: ReleaseDate) : ReleaseLabel

    /** The title is announced but the date is not decided; [year] is a hint when known. */
    data class Announced(val year: Int? = null) : ReleaseLabel

    /** Nothing in the metadata says anything about the release. */
    data object Unknown : ReleaseLabel
}

private val YearMonthRegex = Regex("""^(\d{4})-(\d{2})$""")
private val YearRangeRegex = Regex("""^(\d{4})(?:\s*[–—-]\s*(?:\d{4})?)?$""")
private val IsoPrefixRegex = Regex("""^\d{4}-\d{2}-\d{2}[T\s]""")

private val UnreleasedStatuses = setOf(
    "planned",
    "rumored",
    "rumoured",
    "in production",
    "post production",
    "not_yet_released",
    "not yet released",
    "unreleased",
    "upcoming",
    "announced",
    "tba",
)

private val UndecidedTokens = setOf("tba", "tbd", "tbc", "to be announced", "to be determined", "coming soon", "upcoming")

/**
 * Parses a provider date: ISO date or timestamp, `yyyy-MM`, a bare year, or a year range
 * such as `2025–` / `2021–2028` (the start year is used). Returns null for anything else.
 */
fun parseReleaseDate(raw: String?): ReleaseDate? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val fullIso = when {
        IsoPrefixRegex.containsMatchIn(value) -> parseEpisodeReleaseLocalDate(value) ?: parseIsoCalendarDate(value.take(10))
        else -> parseIsoCalendarDate(value)
    }
    if (fullIso != null) {
        return ReleaseDate(fullIso.substring(0, 4).toInt(), fullIso.substring(5, 7).toInt(), fullIso.substring(8, 10).toInt())
    }
    YearMonthRegex.matchEntire(value)?.let { match ->
        val month = match.groupValues[2].toInt()
        if (month in 1..12) return ReleaseDate(match.groupValues[1].toInt(), month)
    }
    YearRangeRegex.matchEntire(value)?.let { match ->
        return ReleaseDate(match.groupValues[1].toInt())
    }
    return null
}

fun isUnreleasedStatus(status: String?): Boolean {
    val normalized = status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return normalized in UnreleasedStatuses
}

/**
 * Decides how to describe a release. [date] is the raw provider value, [status] the provider's
 * production status (TMDB, AniList, Kitsu...) and [today] a local `yyyy-MM-dd`.
 *
 * A concrete date always wins over a status, except that a year-only date inside the current
 * year with an "unreleased" status is reported as [ReleaseLabel.Announced].
 */
fun resolveReleaseLabel(date: String?, status: String?, today: String): ReleaseLabel =
    resolveReleaseLabel(listOf(date), status, today)

/** Like the single-date overload but takes the most precise parseable candidate. */
fun resolveReleaseLabel(candidates: List<String?>, status: String?, today: String): ReleaseLabel {
    val parsed = candidates.mapNotNull(::parseReleaseDate)
    val date = parsed.firstOrNull { it.isFullDate } ?: parsed.firstOrNull { it.month != null } ?: parsed.firstOrNull()
    val unreleased = isUnreleasedStatus(status)
    if (date == null) {
        val placeholder = candidates.any { it?.trim()?.lowercase() in UndecidedTokens }
        return if (unreleased || placeholder) ReleaseLabel.Announced() else ReleaseLabel.Unknown
    }
    val now = parseReleaseDate(today)?.takeIf { it.isFullDate } ?: return ReleaseLabel.Released(date)
    val order = date.compareToDay(now)
    return when {
        order > 0 -> ReleaseLabel.Upcoming(date)
        unreleased && !date.isFullDate && date.year >= now.year -> ReleaseLabel.Announced(date.year)
        else -> ReleaseLabel.Released(date)
    }
}

/** Full localized date, month and year, or bare year, depending on how much is known. */
fun ReleaseDate.format(localeTag: String): String {
    val iso = toIsoDateOrNull()
    return when {
        iso != null -> formatCompactReleaseDate(iso, localeTag)
        month != null -> formatMonthYear(localeTag)
        else -> year.toString()
    }
}

/** Compact `Mar 2027` form for badges; falls back to the year when the month is unknown. */
fun ReleaseDate.formatMonthYear(localeTag: String): String {
    val m = month ?: return year.toString()
    return formatDateSkeleton("${pad(year, 4)}-${pad(m, 2)}-01", localeTag, "MMMy")
}

private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

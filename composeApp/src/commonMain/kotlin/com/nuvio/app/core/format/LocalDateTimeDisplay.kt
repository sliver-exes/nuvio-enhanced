package com.nuvio.app.core.format

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** Whether the device shows clock times on 24 hours, by its own 12/24-hour setting. */
internal expect fun deviceUses24HourClock(): Boolean

/** The date alone, short and localized. */
internal expect fun formatLocalShortDate(epochMs: Long): String

/** Every clock time shown in the app goes through here: "22:40", or "10:40 PM" on a 12-hour device. */
internal fun formatClockTime(hour: Int, minute: Int, use24Hour: Boolean): String {
    val minutes = minute.toString().padStart(2, '0')
    if (use24Hour) return "${hour.toString().padStart(2, '0')}:$minutes"
    val hour12 = if (hour % 12 == 0) 12 else hour % 12
    return "$hour12:$minutes ${if (hour < 12) "AM" else "PM"}"
}

internal fun formatLocalTime(
    epochMs: Long,
    use24Hour: Boolean,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): String {
    val time = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone)
    return formatClockTime(time.hour, time.minute, use24Hour)
}

fun formatLocalTime(epochMs: Long): String = formatLocalTime(epochMs, deviceUses24HourClock())

fun formatLocalDateTime(epochMs: Long): String =
    "${formatLocalShortDate(epochMs)} ${formatLocalTime(epochMs)}"

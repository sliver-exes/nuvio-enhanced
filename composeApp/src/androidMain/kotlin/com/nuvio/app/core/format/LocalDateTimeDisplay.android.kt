package com.nuvio.app.core.format

import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

object DeviceClockSettings {
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    internal fun uses24Hour(): Boolean {
        val context = appContext
        if (context != null) return DateFormat.is24HourFormat(context)
        return !(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) as? java.text.SimpleDateFormat)
            ?.toPattern().orEmpty().contains('a')
    }
}

internal actual fun deviceUses24HourClock(): Boolean = DeviceClockSettings.uses24Hour()

internal actual fun formatLocalShortDate(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))

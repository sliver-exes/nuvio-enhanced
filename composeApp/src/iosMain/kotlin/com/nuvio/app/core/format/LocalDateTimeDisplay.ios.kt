package com.nuvio.app.core.format

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970

// The "j" skeleton turns into the pattern of the device's 12/24-hour setting; an "a" in it means 12-hour.
internal actual fun deviceUses24HourClock(): Boolean =
    !(NSDateFormatter.dateFormatFromTemplate("j:mm", options = 0u, locale = NSLocale.currentLocale) ?: "").contains('a')

internal actual fun formatLocalShortDate(epochMs: Long): String = NSDateFormatter().apply {
    dateStyle = NSDateFormatterShortStyle
    timeStyle = NSDateFormatterNoStyle
}.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMs / 1_000.0))

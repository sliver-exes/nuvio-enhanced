package com.nuvio.app.features.watchprogress

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.timeIntervalSince1970

actual object CurrentDateProvider {
    private fun isoFormatter(): NSDateFormatter =
        NSDateFormatter().apply {
            locale = NSLocale(localeIdentifier = "en_US_POSIX")
            calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
            dateFormat = "yyyy-MM-dd"
        }

    actual fun todayIsoDate(): String = isoFormatter().stringFromDate(NSDate())

    actual fun localStartOfDayEpochMs(isoDate: String): Long? {
        return isoFormatter().dateFromString(isoDate)?.timeIntervalSince1970?.times(1_000.0)?.toLong()
    }
}

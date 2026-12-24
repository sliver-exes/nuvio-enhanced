package com.nuvio.app.features.watched

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

actual object WatchedClock {
    actual fun nowEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
}

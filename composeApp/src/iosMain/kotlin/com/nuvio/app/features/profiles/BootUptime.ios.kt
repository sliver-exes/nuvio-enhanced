package com.nuvio.app.features.profiles

import platform.Foundation.NSProcessInfo

internal actual fun bootUptimeMs(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

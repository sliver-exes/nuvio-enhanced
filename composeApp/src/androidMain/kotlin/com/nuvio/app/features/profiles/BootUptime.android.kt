package com.nuvio.app.features.profiles

import android.os.SystemClock

internal actual fun bootUptimeMs(): Long = SystemClock.elapsedRealtime()

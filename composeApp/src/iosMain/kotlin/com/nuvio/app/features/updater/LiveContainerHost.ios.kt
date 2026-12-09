package com.nuvio.app.features.updater

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

// LiveContainer exports LC_HOME_PATH to every guest; LiveProcess (multitask) also sets LP_HOME_PATH.
@OptIn(ExperimentalForeignApi::class)
actual fun liveContainerMode(): LiveContainerMode {
    if (getenv("LC_HOME_PATH")?.toKString() == null) return LiveContainerMode.None
    return if (getenv("LP_HOME_PATH")?.toKString() != null) {
        LiveContainerMode.Multitask
    } else {
        LiveContainerMode.Classic
    }
}

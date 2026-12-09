package com.nuvio.app.features.updater

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.posix.getenv
import kotlin.system.exitProcess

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

// The completion handler fires after iOS accepted the URL; quitting earlier would lose the hand-off.
actual fun openUrlAndQuit(url: String) {
    val target = NSURL.URLWithString(url) ?: return
    UIApplication.sharedApplication.openURL(
        url = target,
        options = emptyMap<Any?, Any>(),
        completionHandler = { opened -> if (opened) exitProcess(0) },
    )
}

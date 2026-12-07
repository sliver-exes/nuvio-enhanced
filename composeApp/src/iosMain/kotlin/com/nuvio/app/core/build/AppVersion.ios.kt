package com.nuvio.app.core.build

import platform.Foundation.NSBundle

// Read from Info.plist (MARKETING_VERSION / CURRENT_PROJECT_VERSION) so the compiled framework
// does not change when the version is bumped.
private fun infoString(key: String): String =
    NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String ?: ""

internal actual fun platformVersionName(): String = infoString("CFBundleShortVersionString")

internal actual fun platformVersionCode(): Int = infoString("CFBundleVersion").toIntOrNull() ?: 0

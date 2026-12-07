package com.nuvio.app.core.build

import platform.Foundation.NSBundle

private fun infoString(key: String): String? =
    NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String

internal actual fun platformBundleVersionName(): String? = infoString("CFBundleShortVersionString")

internal actual fun platformBundleVersionCode(): Int? = infoString("CFBundleVersion")?.toIntOrNull()

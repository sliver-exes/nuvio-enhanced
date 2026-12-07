package com.nuvio.app.core.build

/**
 * The version of the app that is running. iOS reads it from the bundle at runtime, because a
 * compile-time constant goes stale when the framework is reused across a version bump.
 */
object InstalledVersion {
    val name: String get() = platformBundleVersionName()?.takeIf { it.isNotBlank() } ?: AppVersionConfig.VERSION_NAME
    val code: Int get() = platformBundleVersionCode() ?: AppVersionConfig.VERSION_CODE
}

internal expect fun platformBundleVersionName(): String?

internal expect fun platformBundleVersionCode(): Int?

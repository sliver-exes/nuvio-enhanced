package com.nuvio.app.core.build

object AppVersionConfig {
    val VERSION_NAME: String get() = platformVersionName()
    val VERSION_CODE: Int get() = platformVersionCode()
}

internal expect fun platformVersionName(): String

internal expect fun platformVersionCode(): Int

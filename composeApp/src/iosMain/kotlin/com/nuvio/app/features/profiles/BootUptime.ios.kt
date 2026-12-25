package com.nuvio.app.features.profiles

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.Foundation.NSProcessInfo
import platform.darwin.*
import platform.posix.*

internal actual fun bootUptimeMs(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

@OptIn(ExperimentalForeignApi::class)
internal actual fun bootId(): String = memScoped {
    val bootTime = alloc<timeval>()
    val size = alloc<ULongVar>()
    size.value = sizeOf<timeval>().convert()
    if (sysctlbyname("kern.boottime", bootTime.ptr, size.ptr, null, 0u) != 0) return@memScoped ""
    "${bootTime.tv_sec}.${bootTime.tv_usec}"
}

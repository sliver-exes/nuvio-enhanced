package com.nuvio.app.features.profiles

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.Foundation.NSProcessInfo
import platform.darwin.*
import platform.posix.*

private const val BOOT_SESSION_UUID_BYTES = 64

internal actual fun bootUptimeMs(): Long =
    (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

// A UUID the kernel makes at every boot. It does not depend on the wall clock, so moving the date
// cannot make the same boot look like a new one (the boot time would follow such a change).
@OptIn(ExperimentalForeignApi::class)
internal actual fun bootId(): String = memScoped {
    val buffer = allocArray<ByteVar>(BOOT_SESSION_UUID_BYTES)
    val size = alloc<ULongVar>()
    size.value = BOOT_SESSION_UUID_BYTES.convert()
    if (sysctlbyname("kern.bootsessionuuid", buffer, size.ptr, null, 0u) != 0) return@memScoped ""
    buffer.toKString()
}

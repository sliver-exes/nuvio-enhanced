@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.rclone

import com.nuvio.app.features.rclone.native.NuvioRcloneFree
import com.nuvio.app.features.rclone.native.NuvioRcloneInitialize
import com.nuvio.app.features.rclone.native.NuvioRcloneRPC
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

/** libnuviorclone.a, linked into the framework by the "nuviorclone" cinterop (native/rclone/include/nuvio_rclone.h). */
private object IosRcloneEngine : RcloneEngine {
    override fun initialize(configPath: String, tpsLimit: Double): String? {
        val error = NuvioRcloneInitialize(configPath, tpsLimit) ?: return null
        return error.toKString().also { NuvioRcloneFree(error) }
    }

    override fun call(method: String, input: String): RcloneEngineResult = memScoped {
        val status = alloc<IntVar>()
        val output = NuvioRcloneRPC(method, input, status.ptr)
        checkNotNull(output) { "the rclone library returned no output" }
        val text = output.toKString()
        NuvioRcloneFree(output)
        RcloneEngineResult(status.value, text)
    }
}

internal actual fun createRcloneEngine(): RcloneEngine? = IosRcloneEngine

internal actual fun secureRandomBytes(size: Int): ByteArray {
    val bytes = ByteArray(size)
    if (size > 0) {
        val result = bytes.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) }
        check(result == errSecSuccess) { "SecRandomCopyBytes failed ($result)" }
    }
    return bytes
}

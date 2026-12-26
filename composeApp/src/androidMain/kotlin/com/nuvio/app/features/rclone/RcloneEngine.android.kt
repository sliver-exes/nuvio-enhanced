package com.nuvio.app.features.rclone

import java.security.SecureRandom

/**
 * JNI entry points of libnuviorclone.so (native/rclone/nuviorclone/exports_android.go). Strings cross as UTF-8
 * byte arrays. nativeRpc answers "<status>\n<json>", nativeInitialize answers an empty array on success.
 */
internal object RcloneJni {
    external fun nativeInitialize(configPath: ByteArray, tpsLimit: Double): ByteArray
    external fun nativeRpc(method: ByteArray, input: ByteArray): ByteArray

    /** Missing from libraries built before the idle trim; calling it then throws UnsatisfiedLinkError. */
    external fun nativeFreeMemory()
}

private object AndroidRcloneEngine : RcloneEngine {
    override fun initialize(configPath: String, tpsLimit: Double): String? =
        RcloneJni.nativeInitialize(configPath.encodeToByteArray(), tpsLimit)
            .decodeToString()
            .ifEmpty { null }

    override fun call(method: String, input: String): RcloneEngineResult {
        val reply = RcloneJni.nativeRpc(method.encodeToByteArray(), input.encodeToByteArray()).decodeToString()
        val newline = reply.indexOf('\n')
        check(newline > 0) { "malformed reply from the rclone library" }
        return RcloneEngineResult(reply.substring(0, newline).toInt(), reply.substring(newline + 1))
    }

    override fun freeMemory(): Boolean = try {
        RcloneJni.nativeFreeMemory()
        true
    } catch (e: UnsatisfiedLinkError) {
        false
    }
}

internal actual fun createRcloneEngine(): RcloneEngine? = try {
    System.loadLibrary("nuviorclone")
    AndroidRcloneEngine
} catch (e: UnsatisfiedLinkError) {
    null
}

private val secureRandom by lazy { SecureRandom() }

internal actual fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

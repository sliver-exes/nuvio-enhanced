package com.nuvio.app.features.rclone

internal class RcloneEngineResult(val status: Int, val output: String)

/**
 * The native rclone library. It runs whatever it is given: the read-only rules live in
 * [RcloneBridge], which is the only caller.
 */
internal interface RcloneEngine {
    /** Returns null once rclone is running, otherwise the reason it could not start. */
    fun initialize(configPath: String, tpsLimit: Double): String?

    /** One rc call. Blocks, so call it off the main thread. [RcloneEngineResult.status] is an HTTP status. */
    fun call(method: String, input: String): RcloneEngineResult

    /**
     * Gives the memory the Go runtime has freed back to the system (debug.FreeOSMemory). False when this library
     * build has no such entry point; the bridge then asks rclone for a plain collection instead.
     */
    fun freeMemory(): Boolean = false
}

/** The platform library, or null when this build does not contain it. */
internal expect fun createRcloneEngine(): RcloneEngine?

internal expect fun secureRandomBytes(size: Int): ByteArray

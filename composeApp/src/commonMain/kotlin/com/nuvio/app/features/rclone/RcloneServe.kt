package com.nuvio.app.features.rclone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * How the serve reads big files (4K remuxes of 40 GB and more). The VFS runs with the cache off: nothing is written
 * to disk and the player's own buffer does the read-ahead, so these two options are the whole tuning.
 *
 * rclone v1.76.0, vfs/vfscommon/options.go: `ChunkSize` (flag vfs_read_chunk_size, line 79, default 128 MiB) is the
 * size of each ranged request to the remote, and `ChunkSizeLimit` (vfs_read_chunk_size_limit, line 84, default off)
 * lets the chunk double after every chunk until it reaches the limit. One chunk is one transaction against the
 * tpslimit of 12, so fewer, larger chunks leave more of the budget to everything else ([requestsFor] models the count;
 * RcloneEngineLifecycleTest pins it). `ReadAhead` (vfs_read_ahead, line 134) only applies to cache mode "full", which would put
 * the video on the phone's disk, so it stays at its default. `ChunkStreams` (line 89) stays 0: parallel streams
 * would only spend the transaction budget faster.
 */
internal object RcloneStreamTuning {
    const val CHUNK_SIZE_BYTES: Long = 256L * 1024 * 1024
    const val CHUNK_SIZE_LIMIT_BYTES: Long = 1024L * 1024 * 1024

    /** Ranged requests needed to read [bytes] sequentially from the start with these settings. */
    fun requestsFor(bytes: Long, chunk: Long = CHUNK_SIZE_BYTES, limit: Long = CHUNK_SIZE_LIMIT_BYTES): Int {
        if (bytes <= 0) return 0
        var read = 0L
        var size = chunk
        var count = 0
        while (read < bytes) {
            read += size
            count++
            if (limit > size) size = minOf(size * 2, limit)
        }
        return count
    }
}

/** Random HTTP basic-auth pair for one local server. Never logged. */
internal class RcloneServeCredentials(val user: String, val password: String) {
    override fun toString() = "RcloneServeCredentials(user=<hidden>, password=<hidden>)"

    companion object {
        fun random(randomBytes: (Int) -> ByteArray = ::secureRandomBytes) = RcloneServeCredentials(
            user = "n" + randomBytes(8).toHex(),
            password = randomBytes(24).toHex(),
        )

        private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}

/** A running read-only server for one remote path. [baseUrl] ends with "/". */
internal class RcloneServer(val id: String, val baseUrl: String, val credentials: RcloneServeCredentials)

/**
 * The only serve/start request the bridge sends: rclone's http server on loopback with an OS-chosen port,
 * basic auth, a read-only VFS, and no HTML listing or zip download.
 *
 * Parameter names follow rclone v1.76.0: cmd/serve/rc.go (serve/start takes type, fs and the server's options),
 * cmd/serve/http/http.go (the "opt" and "vfsOpt" blocks), lib/http (HTTP.ListenAddr, Auth.BasicUser and BasicPass),
 * vfs/vfscommon/options.go (ReadOnly). native/rclone/testdata/serve-start.json is the same request with
 * placeholders; the library smoke test in the rclone workflow starts a server with it.
 */
internal object RcloneServe {
    const val LISTEN_ADDRESS = "127.0.0.1:0"

    fun startParams(fs: String, credentials: RcloneServeCredentials): JsonObject = buildJsonObject {
        put("type", "http")
        put("fs", fs)
        putJsonObject("opt") {
            putJsonObject("HTTP") { putJsonArray("ListenAddr") { add(JsonPrimitive(LISTEN_ADDRESS)) } }
            putJsonObject("Auth") {
                put("BasicUser", credentials.user)
                put("BasicPass", credentials.password)
            }
            put("DisableZip", true)
            put("DisableDirList", true)
        }
        putJsonObject("vfsOpt") {
            put("ReadOnly", true)
            put("ChunkSize", RcloneStreamTuning.CHUNK_SIZE_BYTES)
            put("ChunkSizeLimit", RcloneStreamTuning.CHUNK_SIZE_LIMIT_BYTES)
        }
    }

    /** rclone reports the bound address, e.g. "127.0.0.1:41873". Anything but loopback is refused. */
    fun baseUrl(address: String): String {
        require(address.startsWith("127.0.0.1:") && address.substringAfterLast(':').toIntOrNull() in 1..65535) {
            "rclone server is not on 127.0.0.1"
        }
        return "http://$address/"
    }
}

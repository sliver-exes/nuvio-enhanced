package com.nuvio.app.features.rclone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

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
        putJsonObject("vfsOpt") { put("ReadOnly", true) }
    }

    /** rclone reports the bound address, e.g. "127.0.0.1:41873". Anything but loopback is refused. */
    fun baseUrl(address: String): String {
        require(address.startsWith("127.0.0.1:") && address.substringAfterLast(':').toIntOrNull() in 1..65535) {
            "rclone server is not on 127.0.0.1"
        }
        return "http://$address/"
    }
}

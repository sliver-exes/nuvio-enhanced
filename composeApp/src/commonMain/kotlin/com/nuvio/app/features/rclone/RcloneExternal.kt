package com.nuvio.app.features.rclone

import com.nuvio.app.features.player.ExternalPlayerPlaybackRequest
import kotlin.io.encoding.Base64

/**
 * Hands a cloud stream to an external player (VLC, MX) through the "Open with" flow. The address is the local
 * read-only server (127.0.0.1, random port, basic auth). MX Player takes the Authorization header from the intent's
 * "headers" extra, which the flow already sends. VLC ignores that extra, so the same credentials also go into the URL
 * ("http://user:pass@127.0.0.1:port/..."), for the file and for its sidecar subtitles. Both are best effort: a player
 * that reads neither cannot open the file, and that has not been tried on a device.
 */
internal object RcloneExternal {
    private const val LOOPBACK = "http://127.0.0.1:"

    fun isServeUrl(url: String): Boolean = url.startsWith(LOOPBACK)

    /** The user and password of a "Basic ..." Authorization header, or null. */
    fun credentialsFrom(headers: Map<String, String>): Pair<String, String>? {
        val value = headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value ?: return null
        if (!value.startsWith("Basic ")) return null
        val decoded = runCatching { Base64.decode(value.removePrefix("Basic ").trim()).decodeToString() }.getOrNull() ?: return null
        val colon = decoded.indexOf(':')
        if (colon <= 0) return null
        return decoded.substring(0, colon) to decoded.substring(colon + 1)
    }

    /** [url] with the credentials as user info. The pair is hex (RcloneServeCredentials), so nothing needs escaping. */
    fun withUserInfo(url: String, user: String, password: String): String =
        if (isServeUrl(url)) LOOPBACK.replace("//", "//$user:$password@") + url.removePrefix(LOOPBACK) else url

    /** [request] ready for an external player; any request that is not a local cloud stream comes back unchanged. */
    fun prepare(request: ExternalPlayerPlaybackRequest): ExternalPlayerPlaybackRequest {
        if (!isServeUrl(request.sourceUrl)) return request
        // TODO(rc-engine): keep the serve alive while the player runs. The engine part (part/rc-engine, not on main
        //  yet) adds RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS (RcloneIdle.kt) and RcloneLibrary.holdEngine(ms)
        //  (RcloneLibrary.kt). Once it is merged, call here:
        //      RcloneLibrary.holdEngine(RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS)
        //  and delete this note. Until then the idle stop does not exist either, so nothing can cut the serve.
        val (user, password) = credentialsFrom(request.sourceHeaders) ?: return request
        return request.copy(
            sourceUrl = withUserInfo(request.sourceUrl, user, password),
            subtitles = request.subtitles?.map { it.copy(url = withUserInfo(it.url, user, password)) },
        )
    }
}

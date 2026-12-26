package com.nuvio.app.core.network

/**
 * What a playback or download address points at.
 * - [Remote]: http(s) on another host. Holds the Wi-Fi and wake locks; a dropped connection is retried without a limit.
 * - [Loopback]: http(s) on this device (127.0.0.1, localhost, ::1): torrent and Usenet engines, rclone serve. Holds the
 *   locks; only timeouts and stalls are retried, never a refused connection (the engine is dead, so it fails as before).
 * - [Local]: file, content and everything else. No locks, no network retry.
 */
enum class SourceKind { Remote, Loopback, Local }

fun isLoopbackUrl(url: String?): Boolean {
    val authority = url?.trim()?.substringAfter("://", "")?.substringBefore('/')?.substringBefore('?')
        ?.substringAfterLast('@').orEmpty()
    val host = if (authority.startsWith("[")) authority.substringBefore("]").removePrefix("[") else authority.substringBeforeLast(':')
    return when (host.lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }
}

fun sourceKind(url: String?): SourceKind {
    val scheme = url?.trim()?.substringBefore("://", "")?.lowercase().orEmpty()
    if (scheme != "http" && scheme != "https") return SourceKind.Local
    return if (isLoopbackUrl(url)) SourceKind.Loopback else SourceKind.Remote
}

/** Remote and loopback sources hold the Wi-Fi and wake locks while they play or download. */
fun SourceKind.holdsNetworkLocks(): Boolean = this != SourceKind.Local

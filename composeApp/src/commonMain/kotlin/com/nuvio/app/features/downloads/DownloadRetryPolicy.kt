package com.nuvio.app.features.downloads

internal const val IOS_MAX_AUTO_RETRIES = 4

/**
 * Whether an interrupted in-app transfer is picked up again. It must have written bytes since the
 * attempt began ([bytesNow] beyond [bytesAtAttemptStart]), so a source that never answers still fails.
 */
internal fun shouldRetryIosDownload(retries: Int, bytesAtAttemptStart: Long, bytesNow: Long): Boolean =
    retries < IOS_MAX_AUTO_RETRIES && bytesNow > bytesAtAttemptStart

internal fun iosRetryDelayMillis(retry: Int): Long = (1_000L shl (retry - 1).coerceIn(0, 4)).coerceAtMost(8_000L)

/** Longest wait between two tries after a dropped connection; a drop is never given up on, so it stays short. */
internal const val NETWORK_RETRY_MAX_DELAY_MS = 10_000L

/** 1 s, 2 s, 4 s, 8 s, then 10 s for every further [attempt] (1-based). */
internal fun downloadNetworkRetryDelayMillis(attempt: Int): Long =
    (1_000L shl (attempt - 1).coerceIn(0, 4)).coerceAtMost(NETWORK_RETRY_MAX_DELAY_MS)

/**
 * Whether an NSURLErrorDomain [code] is a dropped or missing connection that a later try can cure:
 * timed out (-1001), cannot find host (-1003), cannot connect to host (-1004), connection lost (-1005),
 * DNS lookup failed (-1006), not connected to the internet (-1009), roaming off (-1018),
 * call is active (-1019), data not allowed (-1020).
 */
internal fun isRetryableNetworkErrorCode(code: Long): Boolean = code in NETWORK_ERROR_CODES

/** NSURLErrorDomain codes that mean the device has no usable connection (not a dead host): -1009, -1018, -1019, -1020. */
internal fun isOfflineErrorCode(code: Long): Boolean = code in setOf(-1009L, -1018L, -1019L, -1020L)

private val NETWORK_ERROR_CODES = setOf(-1001L, -1003L, -1004L, -1005L, -1006L, -1009L, -1018L, -1019L, -1020L)

/**
 * How long a download keeps waiting out dropped connections. While the device is offline it waits without a limit (the
 * network callback ends the wait). While it is online and no byte arrives for [stallLimitMs] (a dead host, refused
 * connections, a torrent without seeds), the drop is no longer waited out: the old retry policy applies and the
 * download can fail, which frees its slot for the queue. Any progress, and any offline spell, restarts the clock.
 */
internal class DropRetryBudget(private val stallLimitMs: Long = DROP_STALL_LIMIT_MS) {
    private var onlineStallSinceMs: Long? = null

    /** A byte arrived, or the network changed. */
    fun reset() {
        onlineStallSinceMs = null
    }

    /** A connection dropped at [nowMs]; true when waiting and asking again is still allowed. */
    fun keepWaiting(nowMs: Long, online: Boolean): Boolean {
        if (!online) {
            onlineStallSinceMs = null
            return true
        }
        val since = onlineStallSinceMs ?: nowMs.also { onlineStallSinceMs = it }
        return nowMs - since < stallLimitMs
    }
}

internal const val DROP_STALL_LIMIT_MS = 10 * 60 * 1000L

/** Marker stored as the message of a Paused download whose folder is not available; the row shows its own text. */
internal const val DOWNLOAD_FOLDER_UNAVAILABLE = "download_folder_unavailable"

/** Downloads (by item id) the platform just paused because the chosen download folder cannot be written. */
internal object DownloadFolderWait {
    private val _waiting = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val waiting: kotlinx.coroutines.flow.StateFlow<Set<String>> = _waiting

    fun set(id: String, isWaiting: Boolean) {
        _waiting.value = if (isWaiting) _waiting.value + id else _waiting.value - id
    }
}

/** The paused-for-folder downloads that can start again: all of them once the folder is available. */
internal fun folderPausedToResume(items: List<DownloadItem>, folderAvailable: Boolean): List<String> =
    if (!folderAvailable) emptyList()
    else items.filter { it.status == DownloadStatus.Paused && it.errorMessage == DOWNLOAD_FOLDER_UNAVAILABLE }.map { it.id }

/** Downloads (by item id) that are running but have lost their connection and are trying again. */
internal object DownloadNetworkWait {
    private val _waiting = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val waiting: kotlinx.coroutines.flow.StateFlow<Set<String>> = _waiting

    fun set(id: String, isWaiting: Boolean) {
        _waiting.value = if (isWaiting) _waiting.value + id else _waiting.value - id
    }
}

/**
 * Whether [url] points at this device (127.0.0.1, localhost, ::1): rclone serve, the torrent and Usenet engines.
 * A socket bound to a cellular or Wi-Fi Network cannot reach loopback, so such a download is never bound.
 */
internal fun isLoopbackDownloadUrl(url: String): Boolean = com.nuvio.app.core.network.isLoopbackUrl(url)

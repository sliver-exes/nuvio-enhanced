package com.nuvio.app.features.fork

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsClock
import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** How long a tap keeps its key: long enough for a burst of taps, short enough that a failed start can be retried. */
internal const val DOWNLOAD_TAP_HOLD_MS = 5_000L

/**
 * One start per key: the second tap on the same link while the first is still being set up (link probe, server
 * preparation, archive sniff) is dropped. The hold ends on [release] or after [holdMs]; the clock is injected.
 */
internal class SingleFlight(
    private val now: () -> Long,
    private val holdMs: Long = DOWNLOAD_TAP_HOLD_MS,
) {
    private val lock = SynchronizedObject()
    private val held = HashMap<String, Long>()

    /** True for the first caller of [key]; false while an earlier start of the same key is still held. */
    fun tryAcquire(key: String): Boolean = synchronized(lock) {
        val at = now()
        val since = held[key]
        if (since != null && at - since in 0 until holdMs) return@synchronized false
        held[key] = at
        true
    }

    fun release(key: String) {
        synchronized(lock) { held.remove(key) }
    }

    fun isHeld(key: String): Boolean = synchronized(lock) {
        val since = held[key] ?: return@synchronized false
        now() - since in 0 until holdMs
    }
}

/** Same link, whatever the fragment or the case of scheme and host. */
internal fun downloadUrlKey(url: String): String {
    val trimmed = url.trim().substringBefore('#')
    val scheme = trimmed.substringBefore("://", "")
    if (scheme.isEmpty()) return trimmed
    val rest = trimmed.substringAfter("://")
    val authority = rest.substringBefore('/').substringBefore('?')
    val tail = rest.substring(authority.length)
    return scheme.lowercase() + "://" + authority.lowercase() + tail
}

/** A download that is still to run or running: a second one of the same link must not start beside it. */
internal fun DownloadStatus.isOngoing(): Boolean =
    this == DownloadStatus.Queued || this == DownloadStatus.Downloading || this == DownloadStatus.Paused

/** The running download of the same stream (same video, same stream identity), if any. */
internal fun activeStreamDownload(items: List<DownloadItem>, videoId: String, streamKey: String): DownloadItem? =
    items.firstOrNull { it.status.isOngoing() && it.videoId == videoId && it.sourceStreamKey == streamKey }

/** The running download of the same resolved link (a bare link from the browser), if any. */
internal fun activeUrlDownload(items: List<DownloadItem>, url: String): DownloadItem? {
    val key = downloadUrlKey(url)
    return items.firstOrNull { it.status.isOngoing() && it.torrent == null && downloadUrlKey(it.sourceUrl) == key }
}

/** Process-wide single-flight for every way to start a download (streams tap, browser dialog, browser Download). */
internal object ForkDownloadGate {
    val flights = SingleFlight(now = { DownloadsClock.nowEpochMs() })
    private val enqueueLock = SynchronizedObject()

    fun streamTapKey(videoId: String, streamKey: String): String = "s:$videoId|$streamKey"

    fun urlTapKey(url: String): String = "u:${downloadUrlKey(url)}"

    /** Check and start are one step: two enqueues racing from two coroutines cannot both pass the check. */
    fun <T> atomically(block: () -> T): T = synchronized(enqueueLock) { block() }
}

internal object ForkDownloadHooks {
    /**
     * Wraps the streams "Download" action of [videoId]: taps on the same stream while its download is being
     * prepared start it once. The enqueue itself is guarded again in DownloadsRepository.
     */
    fun singleFlight(videoId: String, start: (StreamItem) -> Unit): (StreamItem) -> Unit = { stream ->
        if (ForkDownloadGate.flights.tryAcquire(ForkDownloadGate.streamTapKey(videoId, ForkStreamKeys.of(stream)))) start(stream)
    }
}

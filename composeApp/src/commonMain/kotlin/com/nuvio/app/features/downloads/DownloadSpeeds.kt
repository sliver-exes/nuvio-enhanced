package com.nuvio.app.features.downloads

import androidx.compose.runtime.mutableStateMapOf

/** Process-wide speed tracker: fed once from the repository, read by the UI and the notification. */
internal object DownloadSpeedStore {
    val tracker = DownloadSpeedTracker()
}

private const val MIN_SAMPLE_INTERVAL_MS = 500L

internal class DownloadSpeedTracker {
    private val samples = mutableMapOf<String, Sample>()
    val speeds = mutableStateMapOf<String, Long>()

    @Synchronized
    fun record(id: String, downloadedBytes: Long, atEpochMs: Long) {
        val previous = samples[id]
        if (previous == null) {
            samples[id] = Sample(downloadedBytes, atEpochMs)
            return
        }
        val elapsedMs = atEpochMs - previous.atEpochMs
        val receivedBytes = downloadedBytes - previous.bytes
        if (receivedBytes < 0L) {
            samples[id] = Sample(downloadedBytes, atEpochMs)
            return
        }
        if (elapsedMs < MIN_SAMPLE_INTERVAL_MS) return
        samples[id] = Sample(downloadedBytes, atEpochMs)
        val bytesPerSecond = receivedBytes * 1_000L / elapsedMs
        val current = speeds[id]
        speeds[id] = if (current == null) bytesPerSecond else (current * 7L + bytesPerSecond * 3L) / 10L
    }

    @Synchronized
    fun forget(id: String) {
        samples.remove(id)
        speeds.remove(id)
    }

    private data class Sample(val bytes: Long, val atEpochMs: Long)
}

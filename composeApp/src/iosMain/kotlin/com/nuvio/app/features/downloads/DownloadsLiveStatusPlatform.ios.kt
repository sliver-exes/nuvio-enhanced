package com.nuvio.app.features.downloads

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSUserDefaults

internal actual object DownloadsLiveStatusPlatform {
    private const val notificationName = "NuvioDownloadsLiveStatusUpdated"
    private const val userDefaultsPayloadKey = "nuvio.downloads.live_status.payload"

    private val json = Json {
        encodeDefaults = true
    }

    private var lastPayload: String? = null
    // The first call after launch always syncs, so a payload left by a previous process is cleared.
    private var hasSynced = false
    private var lastStatuses: Map<String, DownloadStatus> = emptyMap()

    actual fun onItemsChanged(items: List<DownloadItem>) {
        val finished = finishedTransitions(lastStatuses, items)
        // An unpack shown as a download ends as Completed again: that is not a finished download.
        lastStatuses = items.associate { it.id to if (it.extracting) DownloadStatus.Completed else it.status }
        if (items.any { it.isActive }) DownloadFinishNotifier.requestPermissionIfNeeded() // fork:downloads:notif-permission (a queued download asks too)
        if (finished.isNotEmpty()) DownloadFinishNotifier.notify(finished)

        val primary = items
            .filter { item ->
                item.status == DownloadStatus.Downloading ||
                    item.status == DownloadStatus.Queued ||
                    item.status == DownloadStatus.Paused ||
                    item.status == DownloadStatus.Failed
            }
            .sortedWith(
                compareBy<DownloadItem> { statusPriority(it.status) }
                    .thenByDescending { it.updatedAtEpochMs },
            )
            .firstOrNull()

        val payload = primary?.let { item ->
            json.encodeToString(
                DownloadsLiveStatusPayload(
                    id = item.id,
                    title = item.title,
                    subtitle = item.displaySubtitle,
                    status = if (item.extracting) "Extracting" else item.status.name,
                    downloadedBytes = item.downloadedBytes,
                    totalBytes = item.totalBytes,
                    progressPercent = if (item.totalBytes != null && item.totalBytes > 0L) {
                        ((item.downloadedBytes.toDouble() / item.totalBytes.toDouble()) * 100.0)
                            .toInt()
                            .coerceIn(0, 100)
                    } else {
                        -1
                    },
                ),
            )
        }

        if (hasSynced && payload == lastPayload) return
        hasSynced = true
        lastPayload = payload

        val defaults = NSUserDefaults.standardUserDefaults
        if (payload == null) {
            defaults.removeObjectForKey(userDefaultsPayloadKey)
        } else {
            defaults.setObject(payload, forKey = userDefaultsPayloadKey)
        }

        NSNotificationCenter.defaultCenter.postNotificationName(notificationName, null)
    }

    private fun statusPriority(status: DownloadStatus): Int = when (status) {
        DownloadStatus.Downloading -> 0
        DownloadStatus.Queued -> 1
        DownloadStatus.Paused -> 2
        DownloadStatus.Failed -> 3
        DownloadStatus.Completed -> 4
    }
}

@Serializable
private data class DownloadsLiveStatusPayload(
    val id: String,
    val title: String,
    val subtitle: String,
    val status: String,
    val downloadedBytes: Long,
    val totalBytes: Long? = null,
    val progressPercent: Int,
)

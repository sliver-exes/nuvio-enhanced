package com.nuvio.app.features.fork

import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class BannerPhase { Starting, Downloading, Failed, Done, Rejected }

internal data class BannerEntry(
    val downloadId: String?,
    val title: String,
    val phase: BannerPhase,
    /** 0 to 100 while the size is known. */
    val percent: Int? = null,
    /** Why it failed: the transfer's own message, or null when it gave none. */
    val reason: String? = null,
    /** Why it never started, when the queue refused it. */
    val rejected: DownloadEnqueueResult? = null,
)

internal data class BannerState(
    val entries: List<BannerEntry>,
    val expiresAtMs: Long,
)

/**
 * The in-app banner for downloads that were just queued. Starts close together share one banner;
 * it follows each download live until it expires [visibleMs] after the latest start.
 * Pure state with an injected clock, so a test can drive it.
 */
internal class DownloadBannerModel(
    private val now: () -> Long,
    private val visibleMs: Long = BANNER_VISIBLE_MS,
) {
    private val _state = MutableStateFlow<BannerState?>(null)
    val state: StateFlow<BannerState?> = _state

    fun started(downloadId: String, title: String) = add(BannerEntry(downloadId, title, BannerPhase.Starting))

    fun rejected(title: String, result: DownloadEnqueueResult) =
        add(BannerEntry(null, title, BannerPhase.Rejected, rejected = result))

    private fun add(entry: BannerEntry) {
        expired()
        val current = _state.value
        _state.value = BannerState(
            entries = (current?.entries.orEmpty()) + entry,
            expiresAtMs = now() + visibleMs,
        )
    }

    /** Follows the download list: a tracked download's progress, failure, completion or removal. */
    fun onItems(items: List<DownloadItem>) {
        val current = _state.value ?: return
        val byId = items.associateBy { it.id }
        var changed = false
        val updated = current.entries.mapNotNull { entry ->
            val id = entry.downloadId ?: return@mapNotNull entry
            val item = byId[id]
            if (item == null) {
                changed = true
                return@mapNotNull null
            }
            val next = entry.follow(item)
            if (next != entry) changed = true
            next
        }
        if (!changed) return
        _state.value = if (updated.isEmpty()) null else current.copy(entries = updated)
    }

    /** Drops the banner once its time is up. */
    fun tick() {
        expired()
    }

    fun dismiss() {
        _state.value = null
    }

    /** The Open Downloads button: the banner goes and the app navigates. */
    fun openDownloads(navigate: () -> Unit) {
        dismiss()
        navigate()
    }

    private fun expired(): BannerState? {
        val current = _state.value ?: return null
        if (now() < current.expiresAtMs) return null
        _state.value = null
        return current
    }

    companion object {
        const val BANNER_VISIBLE_MS = 30_000L
    }
}

private fun BannerEntry.follow(item: DownloadItem): BannerEntry = when (item.status) {
    DownloadStatus.Queued -> copy(phase = BannerPhase.Starting, percent = null, reason = null)
    DownloadStatus.Downloading, DownloadStatus.Paused -> {
        val total = item.totalBytes
        val percent = if (total != null && total > 0L) {
            ((item.downloadedBytes.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else {
            null
        }
        val begun = item.downloadedBytes > 0L || percent != null
        copy(phase = if (begun) BannerPhase.Downloading else BannerPhase.Starting, percent = percent, reason = null)
    }
    DownloadStatus.Completed -> copy(phase = BannerPhase.Done, percent = 100, reason = null)
    DownloadStatus.Failed -> copy(phase = BannerPhase.Failed, percent = null, reason = item.errorMessage?.takeIf { it.isNotBlank() })
}

/** How many entries are in each phase, for the collapsed banner's summary line. */
internal data class BannerCounts(val downloading: Int, val failed: Int, val done: Int)

internal fun BannerState.counts(): BannerCounts = BannerCounts(
    downloading = entries.count { it.phase == BannerPhase.Starting || it.phase == BannerPhase.Downloading },
    failed = entries.count { it.phase == BannerPhase.Failed || it.phase == BannerPhase.Rejected },
    done = entries.count { it.phase == BannerPhase.Done },
)

/** Entries the queue accepted; the collapsed banner's "started" count. */
internal fun BannerState.startedCount(): Int = entries.count { it.phase != BannerPhase.Rejected }

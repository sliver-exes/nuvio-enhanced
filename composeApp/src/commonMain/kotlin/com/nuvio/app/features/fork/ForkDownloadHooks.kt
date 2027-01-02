package com.nuvio.app.fork

import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.downloads.DownloadHostBudget
import com.nuvio.app.features.p2p.hasRoomFor

/**
 * Downloader hooks (4.4.1): faster segmented downloads, the zip free-space gate. Upstream files call these in
 * one line each, marked `// fork:dl:<name>`; the map is docs/FORK-PATCHES.md.
 */
internal object ForkDownloadHooks {
    /** Connections the running downloads hold per server, shared by every download. */
    val hostBudget = DownloadHostBudget()

    /**
     * The size of the file behind [url] when it serves byte ranges (one small Range request, short deadline), else null.
     * Learns the length of a link that sends no Content-Length or does not say it accepts ranges.
     */
    fun probeRangeTotal(url: String, headers: Map<String, String>): Long? {
        val source = ArchivePlatform.openRemoteSource(url, headers) ?: return null
        return try {
            source.length.takeIf { it > 0L }
        } finally {
            source.close()
        }
    }

    /**
     * True when a zip of one video must be unpacked while it downloads because the phone cannot hold the
     * archive and the unpacked video together. With room (or an unknown free size) the zip downloads whole, at full
     * speed over several connections, and is unpacked afterwards.
     */
    fun zipNeedsStreaming(freeBytes: Long?, archiveLength: Long, videoSize: Long): Boolean =
        freeBytes != null && !hasRoomFor(freeBytes, archiveLength + videoSize)
}

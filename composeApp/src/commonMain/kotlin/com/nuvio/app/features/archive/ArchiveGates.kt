package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.LOOPBACK_PATH_PREFIX
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** What a played download turned out to hold. */
internal class ArchiveGateInfo(
    val item: DownloadItem,
    val uri: String,
    val plan: ArchiveVideoPlan,
    val archiveBytes: Long,
    val freeBytes: Long?,
) {
    /** The video can be read in place (stored entry or stored-block deflate). */
    val canPlayDirect: Boolean get() = plan.randomAccess

    val space: SpaceVerdict get() = checkExtractSpace(plan.videoSize, freeBytes)
}

/** Looks at a download the user is about to play and spots one that holds a zip instead of a video. */
internal object ArchivePlayGate {
    /**
     * Null for everything that is not a single-video zip. Files named like a video skip the check
     * entirely, so ordinary downloads cost nothing; the rest read 8 KB.
     */
    suspend fun inspect(item: DownloadItem, uri: String): ArchiveGateInfo? = withContext(Dispatchers.IO) {
        // An ordinary download is named like a video: no file access at all.
        if (isVideoFileName(item.fileName) && isVideoFileName(uri.substringBefore('?'))) return@withContext null
        val name = ArchivePlatform.fileName(uri).ifBlank { item.fileName }
        if (isVideoFileName(name)) return@withContext null
        val head = ArchivePlatform.readHead(uri, SNIFF_BYTES)
        if (sniffContent(head) != ArchiveFormat.Zip) return@withContext null
        val source = ArchivePlatform.openLocalSource(uri) ?: return@withContext null
        try {
            val plan = runCatching { peekZip(source).video }.getOrNull() ?: return@withContext null
            ArchiveGateInfo(item, uri, plan, source.length, ArchivePlatform.freeBytesNear(uri))
        } finally {
            source.close()
        }
    }

    /** Loopback URL that plays the video inside the local zip at [info]'s uri without extracting. */
    fun playDirect(info: ArchiveGateInfo): String? =
        info.plan.mapping.toVirtualFile(SegmentSource.Saf(info.uri), info.plan.entryName.substringAfterLast('/'))
            ?.let { ArchiveServers.serve(it) }

    /**
     * Loopback URL for playing now: in place when the entry is readable by offset, otherwise decoded into a
     * scratch file next to the archive while it plays. Blocks until the player can start.
     */
    suspend fun play(info: ArchiveGateInfo): String? = withContext(Dispatchers.IO) {
        if (info.canPlayDirect) {
            playDirect(info)
        } else {
            ArchivePlayWhileExtracting.start(info.uri, info.plan.entryIndex, { ArchivePlatform.openLocalSource(info.uri) })
        }
    }
}

/** Zip links from add-ons ("movie.zip" streams) play through the same loopback server over HTTP Range. */
internal object ArchiveStreamGate {
    private val rejected = HashSet<String>()

    /** True when [url] is worth a peek: an http(s) link whose path ends in .zip and is not one of our own servers. */
    fun worthProbing(url: String?): Boolean {
        if (url == null) return false
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (lower.startsWith("http://127.0.0.1:") && "/$LOOPBACK_PATH_PREFIX/" in lower) return false
        return lower.substringBefore('?').substringBefore('#').endsWith(".zip")
    }

    /**
     * The loopback URL that serves the single video of the remote zip at [url], or null when the link is not
     * a zip of one stored-readable video (then it plays as given). Costs a few small Range requests.
     */
    suspend fun proxied(url: String, headers: Map<String, String>): String? {
        if (!worthProbing(url) || url in rejected) return null
        return withContext(Dispatchers.IO) {
            val probe = ArchivePlatform.openRemoteSource(url, headers)
            if (probe == null) {
                rejected += url
                return@withContext null
            }
            val plan = try {
                runCatching { peekZip(probe).video }.getOrNull()
            } finally {
                probe.close()
            }
            if (plan == null || !plan.randomAccess) {
                rejected += url
                return@withContext null
            }
            plan.mapping.toVirtualFile(SegmentSource.Remote(url, headers), plan.entryName.substringAfterLast('/'))
                ?.let { ArchiveServers.serve(it) }
        }
    }
}

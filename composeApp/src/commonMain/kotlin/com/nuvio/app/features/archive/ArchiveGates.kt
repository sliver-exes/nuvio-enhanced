package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsClock
import com.nuvio.app.features.downloads.LOOPBACK_PATH_PREFIX
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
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
        if (ArchiveExtractors.forHeader(head) == null) return@withContext null
        val source = ArchivePlatform.openLocalSource(uri) ?: return@withContext null
        try {
            val plan = runCatching { peekVideoPlan(source) }.getOrNull() ?: return@withContext null
            ArchiveGateInfo(item, uri, plan, source.length, ArchivePlatform.freeBytesNear(uri))
        } finally {
            source.close()
        }
    }

    /** True when the local file at [uri] is an archive by its bytes (any registered format); a file named like a video is not read. */
    suspend fun isArchive(item: DownloadItem, uri: String): Boolean = withContext(Dispatchers.IO) {
        if (isVideoFileName(item.fileName) && isVideoFileName(uri.substringBefore('?'))) return@withContext false
        val name = ArchivePlatform.fileName(uri).ifBlank { item.fileName }
        if (isVideoFileName(name)) return@withContext false
        ArchiveExtractors.forHeader(ArchivePlatform.readHead(uri, SNIFF_BYTES)) != null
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
            ArchivePlayWhileExtracting.start(
                entryIndex = info.plan.entryIndex,
                openArchive = { ArchivePlatform.openLocalSource(info.uri) },
                createOutput = { name -> ArchivePlatform.createOutput(info.uri, name) },
                freeBytes = { ArchivePlatform.freeBytesNear(info.uri) },
            )
        }
    }
}

private const val REJECT_MEMORY_MS = 60_000L

private fun now(): Long = DownloadsClock.nowEpochMs()

/**
 * Links that did not probe as streamable, remembered for [ttlMs] only: a timeout, a 5xx or a moment offline must not
 * make the same link play as a raw zip until the app restarts. Keyed by link and time.
 */
internal class RejectedLinks(private val ttlMs: Long) {
    private val at = HashMap<String, Long>()
    private val lock = SynchronizedObject()

    fun add(url: String, nowMs: Long) {
        synchronized(lock) { at[url] = nowMs }
    }

    fun contains(url: String, nowMs: Long): Boolean = synchronized(lock) {
        val since = at[url] ?: return false
        if (nowMs < since || nowMs - since >= ttlMs) {
            at.remove(url)
            false
        } else {
            true
        }
    }
}

/** Zip links from add-ons ("movie.zip" streams) play through the same loopback server over HTTP Range. */
internal object ArchiveStreamGate {
    private val rejected = RejectedLinks(REJECT_MEMORY_MS)

    /** True for the loopback links this app serves itself (growing files, archive proxies). */
    fun isOwnLoopback(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return true
        return lower.startsWith("http://127.0.0.1:") && "/$LOOPBACK_PATH_PREFIX/" in lower
    }

    /** True when [url] is worth a peek: an http(s) link whose path ends in .zip and is not one of our own servers. */
    fun worthProbing(url: String?, nameHint: String? = null): Boolean {
        if (url == null) return false
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (lower.startsWith("http://127.0.0.1:") && "/$LOOPBACK_PATH_PREFIX/" in lower) return false
        // A link like download.php?id=7 carries no extension; the caller may know the name from Content-Disposition.
        if (nameHint != null && isArchiveUrl(nameHint.lowercase().trim())) return true
        return isArchiveUrl(lower.substringBefore('?').substringBefore('#'))
    }

    /**
     * The loopback URL that plays the single video of the remote archive at [url] without downloading it, or null
     * when the link is not an archive of one video (then it plays as given). Costs a few small Range requests.
     * Stored entries are served in place (seeking works); compressed ones decode into a scratch file while the
     * player runs, starting after 8 MB, with seeks ahead of the decoder waiting.
     */
    suspend fun proxied(url: String, headers: Map<String, String>, nameHint: String? = null): String? {
        if (!worthProbing(url, nameHint) || rejected.contains(url, now())) return null
        return withContext(Dispatchers.IO) {
            val served = guardedArchiveProbe {
                val probe = ArchivePlatform.openRemoteSource(url, headers) ?: return@guardedArchiveProbe null
                val result = try {
                    StreamMappers.map(
                        StreamProbe(probe, SegmentSource.Remote(url, headers), nameHint?.takeIf { it.isNotBlank() } ?: url.substringBefore('?').substringAfterLast('/')),
                    )
                } finally {
                    probe.close()
                }
                when (result) {
                    is StreamMapResult.Mapped -> ArchiveServers.serve(result.file)
                    is StreamMapResult.Refused ->
                        if (result.reason == NotStreamable.Compressed || result.reason == NotStreamable.Solid) {
                            ArchivePlayWhileExtracting.start(
                                entryIndex = null,
                                openArchive = { ArchivePlatform.openRemoteSource(url, headers) },
                                createOutput = ArchivePlatform::createScratchOutput,
                                freeBytes = ArchivePlatform::scratchFreeBytes,
                            )
                        } else {
                            null
                        }
                    null -> null
                }
            }
            if (served == null) rejected.add(url, now())
            served
        }
    }
}

/** Runs an archive probe; a network or format failure (timeout, reset, bad range reply) means "not playable", never a crash. */
internal suspend fun <T : Any> guardedArchiveProbe(block: suspend () -> T?): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

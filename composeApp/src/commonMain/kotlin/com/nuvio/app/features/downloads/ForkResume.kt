package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

// fork:resume — a download whose link changed keeps its partial file and finished ranges (issue 22).
// Fork-only file: pure rules, no platform code. The transfers (Android, iOS) and the repository call into it.

/** Statuses a time-limited link answers with once it has expired or been revoked. */
internal fun isExpiredLinkStatus(statusCode: Int): Boolean =
    statusCode == 401 || statusCode == 403 || statusCode == 404 || statusCode == 410

/** The partial file is not the file the new link serves; the partial stays on disk untouched. */
internal class DownloadDifferentFileException(val reason: String) : RuntimeException("Other file: $reason")

/** Kept as the failed item's message; the rows map it to the user's text. */
internal const val DOWNLOAD_OTHER_FILE = "download_other_file"

/** What a finished transfer attempt tells the repository beyond its message. */
internal enum class ResumeFailure { ExpiredLink, OtherFile }

/** Set by the platform transfer when it fails, read once by the repository's failure handler. */
internal object ForkResumeSignals {
    private val lock = SynchronizedObject()
    private val marks = HashMap<String, ResumeFailure>()

    fun mark(downloadId: String, failure: ResumeFailure) = synchronized(lock) { marks[downloadId] = failure }

    fun markStatus(downloadId: String, statusCode: Int) {
        if (isExpiredLinkStatus(statusCode)) mark(downloadId, ResumeFailure.ExpiredLink)
    }

    fun take(downloadId: String): ResumeFailure? = synchronized(lock) { marks.remove(downloadId) }
}

internal sealed interface SameFile {
    /**
     * The new link serves the partial file's bytes. [prefixOnly] is set when the head matched but a later finished
     * range did not: only the contiguous part may be kept. [validator] is what the new link reports, for the record.
     */
    data class Yes(val prefixOnly: Boolean, val validator: String?) : SameFile

    /** Proven to be another file (size, validator or bytes differ, or the link cannot serve ranges). */
    data class No(val reason: String) : SameFile

    /** The new link did not answer usefully (an error status, no answer): nothing is known, nothing may be thrown away. */
    data class Unverified(val reason: String, val statusCode: Int?) : SameFile
}

/**
 * Checks that a partial file made of the [finished] byte ranges (half-open, sorted, apart) can be continued from the
 * link [fetchRemote] asks. It must report the same total length [expectedTotal]; its validator must equal
 * [previousValidator] when both exist (ETag, else Last-Modified); and a [RESUME_PROBE_BYTES] sample at the start and at
 * the end of the first finished range, and at the end of the last one, must equal the bytes on disk. The first range
 * decides; a mismatch in a later range only limits what is kept ([SameFile.Yes.prefixOnly]).
 *
 * [readLocal] returns exactly `length` bytes at `offset`. [fetchRemote] requests the inclusive range and returns null
 * when the request failed.
 */
internal suspend fun checkSameFile(
    finished: List<Pair<Long, Long>>,
    expectedTotal: Long?,
    previousValidator: String?,
    readLocal: (offset: Long, length: Int) -> ByteArray,
    fetchRemote: suspend (start: Long, endInclusive: Long) -> RangeProbe?,
): SameFile {
    val ranges = finished.filter { it.second > it.first }
    if (ranges.isEmpty()) return SameFile.Unverified("nothing downloaded yet", null)
    if (expectedTotal == null || expectedTotal <= 0L) return SameFile.No("previous file size unknown")
    if (ranges.last().second > expectedTotal) return SameFile.No("partial file is larger than the file")

    var validator: String? = null

    /** Null when [start, start+length) matches; else the verdict that stops the check. */
    suspend fun compare(start: Long, length: Int, first: Boolean): SameFile? {
        val probe = fetchRemote(start, start + length - 1) ?: return SameFile.Unverified("no answer", null)
        if (probe.statusCode == 200) return SameFile.No("the new link does not serve byte ranges")
        if (probe.statusCode != 206) return SameFile.Unverified("HTTP ${probe.statusCode}", probe.statusCode)
        val range = parseHttpContentRange(probe.contentRange) ?: return SameFile.No("no usable Content-Range")
        if (range.total != null && range.total != expectedTotal) {
            return SameFile.No("size ${range.total} instead of $expectedTotal")
        }
        if (range.start != start || range.end != start + length - 1) return SameFile.No("answered another range")
        if (first) {
            validator = probe.validator
            if (previousValidator != null && validator != null && previousValidator != validator) {
                return SameFile.No("validator changed")
            }
        }
        if (probe.bytes.size != length || !probe.bytes.contentEquals(readLocal(start, length))) {
            return SameFile.No("bytes differ at $start")
        }
        return null
    }

    val head = ranges.first()
    val headLength = minOf(head.second - head.first, RESUME_PROBE_BYTES.toLong()).toInt()
    compare(head.first, headLength, first = true)?.let { return it }
    val tailStart = maxOf(head.first + headLength, head.second - RESUME_PROBE_BYTES)
    if (tailStart < head.second) compare(tailStart, (head.second - tailStart).toInt(), first = false)?.let { return it }

    var prefixOnly = false
    if (ranges.size > 1) {
        val last = ranges.last()
        val length = minOf(last.second - last.first, RESUME_PROBE_BYTES.toLong()).toInt()
        if (compare(last.second - length, length, first = false) != null) prefixOnly = true
    }
    return SameFile.Yes(prefixOnly, validator)
}

/** The finished ranges of a partial file that has only its contiguous [prefix] on disk. */
internal fun prefixRanges(prefix: Long): List<Pair<Long, Long>> = if (prefix > 0L) listOf(0L to prefix) else emptyList()

// ---- attaching a new link to an unfinished download ------------------------------------------------------------------

/**
 * The unfinished bare-link download a link for the same file should continue: a paused or failed one (not a torrent,
 * not from a title) that shows the same file name and has bytes on disk of a file of known size. Null when the link is
 * the one it already has (an ordinary duplicate) or nothing matches.
 */
internal fun pickPartialToAttach(items: List<DownloadItem>, shownName: String, newUrl: String): DownloadItem? =
    items.firstOrNull {
        it.isResumable && it.torrent == null && it.parentMetaId.startsWith("browser:") &&
            it.streamTitle == shownName && it.sourceUrl != newUrl &&
            it.downloadedBytes > 0L && (it.totalBytes ?: 0L) > 0L
    }

/** The record after a new link is attached in place: same file name, so its `.part` and finished ranges stay. */
internal fun DownloadItem.withNewSource(url: String, headers: Map<String, String>, now: Long): DownloadItem = copy(
    sourceUrl = url,
    sourceHeaders = headers,
    // The transfer checks the new link against the partial before it writes a byte.
    resumeFromFileName = fileName,
    status = DownloadStatus.Queued,
    errorMessage = null,
    localFileUri = null,
    updatedAtEpochMs = now,
)

// ---- finding a fresh link for an expired one -----------------------------------------------------------------------

/**
 * Among the streams an addon gives now for the same video, the one that is this download's source: the same stream
 * key first (an unchanged link), else the same addon with the same name and description (the link changed, the
 * stream did not). Null when none is left, and for downloads that did not come from a stream.
 */
internal fun pickReresolved(item: DownloadItem, streams: List<StreamItem>): StreamItem? {
    if (item.torrent != null || item.providerAddonId == null) return null
    val sameAddon = streams.filter { it.addonId == item.providerAddonId }
    item.sourceStreamKey?.let { key ->
        sameAddon.firstOrNull { com.nuvio.app.features.fork.ForkStreamKeys.of(it) == key }?.let { return it }
    }
    return sameAddon.firstOrNull { it.streamLabel == item.streamTitle && it.streamSubtitle == item.streamSubtitle }
}

/** Downloads a fresh link can be looked up for: a stream of an addon, not a torrent, cloud file or browser link. */
internal fun DownloadItem.canRefreshLink(): Boolean =
    torrent == null && providerAddonId != null && !parentMetaId.startsWith("browser:") && isResumable

/**
 * Lets one automatic re-resolve run per failure: a second one is allowed only after the download has moved past the
 * bytes it had at the last try, so a link that keeps failing does not loop.
 */
internal class ReresolveGate {
    private val lock = SynchronizedObject()
    private val lastBytes = HashMap<String, Long>()

    fun tryAcquire(downloadId: String, downloadedBytes: Long): Boolean = synchronized(lock) {
        val previous = lastBytes[downloadId]
        if (previous != null && downloadedBytes <= previous) return false
        lastBytes[downloadId] = downloadedBytes
        true
    }

    fun forget(downloadId: String) = synchronized(lock) { lastBytes.remove(downloadId) }
}

package com.nuvio.app.features.downloads

/** A parsed `Content-Range` response header. [start] and [end] are null for the unsatisfied-range form of a 416 (`bytes star-slash-total`). */
internal data class HttpContentRange(val start: Long?, val end: Long?, val total: Long?)

internal fun parseHttpContentRange(value: String?): HttpContentRange? {
    val match = CONTENT_RANGE.matchEntire(value?.trim().orEmpty()) ?: return null
    val total = match.groupValues[3].toLongOrNull()
    if (match.groupValues[1] == "*") {
        return if (total != null) HttpContentRange(null, null, total) else null
    }
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    if (end < start || (total != null && end >= total)) return null
    return HttpContentRange(start, end, total)
}

private val CONTENT_RANGE = Regex("bytes (\\d+|\\*)-?(\\d*)/(\\d+|\\*)")

/** What to do with a response to a request that asked to continue at some byte offset. */
internal sealed interface RangeOutcome {
    /** No offset was requested; the body is the whole file. */
    data object Fresh : RangeOutcome

    /** A 206 that starts exactly at the requested offset: append the body to the partial file. */
    data object Resume : RangeOutcome

    /** The partial file is already the whole file; nothing is left to fetch. */
    data object AlreadyComplete : RangeOutcome

    /** The server did not give the requested bytes: drop the partial file and start from zero. */
    data class Restart(val reason: String) : RangeOutcome

    /** Not a range answer at all (an error status); the caller reports or retries it. */
    data object Failed : RangeOutcome
}

/**
 * Decides how to use a response to a request for `bytes=[requestedOffset]-`.
 * [knownTotal] is the file size learned earlier, when there is one; a different size means a different file.
 */
internal fun classifyRangeResponse(
    requestedOffset: Long,
    statusCode: Int,
    contentRange: String?,
    knownTotal: Long?,
): RangeOutcome {
    val range = parseHttpContentRange(contentRange)
    if (requestedOffset <= 0L) {
        return if (statusCode in 200..299) RangeOutcome.Fresh else RangeOutcome.Failed
    }
    return when (statusCode) {
        206 -> when {
            range?.start == null -> RangeOutcome.Restart("206 without a usable Content-Range")
            range.start != requestedOffset -> RangeOutcome.Restart("206 starts at ${range.start}, not $requestedOffset")
            knownTotal != null && range.total != null && range.total != knownTotal ->
                RangeOutcome.Restart("file size changed from $knownTotal to ${range.total}")
            else -> RangeOutcome.Resume
        }
        200 -> RangeOutcome.Restart("server ignored the Range request")
        416 -> if (range?.total != null && range.total == requestedOffset) {
            RangeOutcome.AlreadyComplete
        } else {
            RangeOutcome.Restart("range not satisfiable")
        }
        else -> RangeOutcome.Failed
    }
}

/** One answer to a small ranged probe request. */
internal class RangeProbe(val statusCode: Int, val contentRange: String?, val bytes: ByteArray, val validator: String? = null) // fork:resume:probe-validator

internal sealed interface ResumeVerdict {
    /** The partial file is the start of the same file the new source serves: continue at [offset]. */
    data class Resume(val offset: Long) : ResumeVerdict

    data class Restart(val reason: String) : ResumeVerdict
}

internal const val RESUME_PROBE_BYTES = 64 * 1024

/**
 * Checks that a partial file of [localLength] bytes can be continued from another source (or after a
 * validator mismatch). The new source must report the same total size [expectedTotal], and the bytes
 * it serves for the first and the last [RESUME_PROBE_BYTES] of the partial range must equal the local
 * ones. Anything else, including a failed probe, is a restart; a wrong resume would corrupt the file.
 *
 * [readLocal] returns exactly `length` bytes at `offset` of the partial file. [fetchRemote] requests the
 * inclusive range `start..endInclusive` and returns null when the request failed.
 */
internal suspend fun verifyResumeOverlap(
    localLength: Long,
    expectedTotal: Long?,
    readLocal: (offset: Long, length: Int) -> ByteArray,
    fetchRemote: suspend (start: Long, endInclusive: Long) -> RangeProbe?,
): ResumeVerdict {
    if (localLength <= 0L) return ResumeVerdict.Restart("nothing downloaded yet")
    if (expectedTotal == null || expectedTotal <= 0L) return ResumeVerdict.Restart("previous file size unknown")
    if (localLength > expectedTotal) return ResumeVerdict.Restart("partial file is larger than the file")

    suspend fun matches(start: Long, length: Int): Boolean {
        val probe = fetchRemote(start, start + length - 1) ?: return false
        if (probe.statusCode != 206) return false
        val range = parseHttpContentRange(probe.contentRange) ?: return false
        if (range.start != start || range.end != start + length - 1 || range.total != expectedTotal) return false
        if (probe.bytes.size != length) return false
        return probe.bytes.contentEquals(readLocal(start, length))
    }

    val headLength = minOf(localLength, RESUME_PROBE_BYTES.toLong()).toInt()
    if (!matches(0L, headLength)) return ResumeVerdict.Restart("start of the file differs")
    val tailStart = maxOf(0L, localLength - RESUME_PROBE_BYTES)
    if (tailStart >= headLength.toLong() && !matches(tailStart, (localLength - tailStart).toInt())) {
        return ResumeVerdict.Restart("end of the partial file differs")
    }
    return ResumeVerdict.Resume(localLength)
}

/** What to do with a 200 answer to a request for `bytes=[offset]-`, which a server that ignores Range sends. */
internal sealed interface NoRangePlan {
    /** The body is the whole file again: discard its first [offset] bytes (checking the tail) and keep the rest. */
    data class CatchUp(val offset: Long) : NoRangePlan

    data class Restart(val reason: String) : NoRangePlan
}

/**
 * Decides whether a 200 body can stand in for the missing range. The partial file is kept only when the
 * body has exactly the known size and the validator has not changed; [CatchUpVerifier] then checks the
 * bytes themselves. A different size or validator means a different file, so the download starts over.
 */
internal fun planNoRangeCatchUp(
    offset: Long,
    contentLength: Long?,
    knownTotal: Long?,
    previousValidator: String?,
    responseValidator: String?,
): NoRangePlan = when {
    offset <= 0L -> NoRangePlan.Restart("nothing downloaded yet")
    knownTotal == null || contentLength == null -> NoRangePlan.Restart("file size unknown")
    contentLength != knownTotal -> NoRangePlan.Restart("file size changed from $knownTotal to $contentLength")
    offset > knownTotal -> NoRangePlan.Restart("partial file is larger than the file")
    previousValidator != null && responseValidator != null && previousValidator != responseValidator ->
        NoRangePlan.Restart("validator changed")
    else -> NoRangePlan.CatchUp(offset)
}

/**
 * Whether a response shows the server can serve byte ranges: a 206, a `Content-Range`, or
 * `Accept-Ranges: bytes`. A server showing none of these (a plain 200 stream) cannot be seeked or resumed.
 */
internal fun responseSupportsRanges(statusCode: Int, acceptRanges: String?, contentRange: String?): Boolean =
    statusCode == 206 || contentRange != null || acceptRanges?.trim().equals("bytes", ignoreCase = true)

/** How many trailing bytes of a partial file of [offset] bytes are compared while catching up. */
internal fun catchUpTailLength(offset: Long): Int = minOf(offset, RESUME_PROBE_BYTES.toLong()).toInt()

/**
 * Consumes the first [offset] bytes of a full-file body that replaces a missing range reply, and checks
 * that its last [localTail] bytes equal the end of the partial file ([localTail] is that file's last
 * `catchUpTailLength(offset)` bytes). Feed it chunks no longer than [nextChunk]; once [isDone], the
 * next body byte is file byte [offset] and [matches] says whether the body is the same file.
 */
internal class CatchUpVerifier(private val offset: Long, private val localTail: ByteArray) {
    private val tailStart = offset - localTail.size
    private var consumed = 0L

    var matches: Boolean = true
        private set

    val isDone: Boolean get() = consumed >= offset

    /** The largest chunk that does not run past the discarded prefix. */
    fun nextChunk(bufferSize: Int): Int = minOf(bufferSize.toLong(), offset - consumed).toInt()

    fun accept(buffer: ByteArray, count: Int) {
        require(count <= nextChunk(buffer.size)) { "chunk runs past the discarded prefix" }
        val from = maxOf(consumed, tailStart)
        val to = consumed + count
        for (position in from until to) {
            if (buffer[(position - consumed).toInt()] != localTail[(position - tailStart).toInt()]) matches = false
        }
        consumed = to
    }
}

/**
 * Whether a transfer attempt gained anything new and so deserves a fresh retry budget. [attemptStartBytes]
 * is where the attempt began, so a catch-up that only re-reads bytes already on disk is not progress.
 */
internal fun madeNewProgress(bytes: Long, shownBytes: Long, attemptStartBytes: Long): Boolean =
    bytes > maxOf(shownBytes, attemptStartBytes)

/** How a new download for content that already has a download record should treat the old one. */
internal enum class ReplacementKind {
    /** Nothing to replace. */
    None,

    /** The old file is complete: keep it playable until the new download has finished, then delete it. */
    KeepOldUntilDone,

    /** The old download is unfinished and its partial file may be continued from the new source. */
    AdoptPartial,

    /** The old download is unfinished and its partial file is of no use. */
    Discard,
}

internal fun planReplacement(
    existing: DownloadItem?,
    existingHasPlayableFile: Boolean,
    newIsTorrent: Boolean,
): ReplacementKind = when {
    existing == null -> ReplacementKind.None
    existing.status == DownloadStatus.Completed ->
        if (existingHasPlayableFile) ReplacementKind.KeepOldUntilDone else ReplacementKind.Discard
    existing.torrent != null || newIsTorrent -> ReplacementKind.Discard
    existing.downloadedBytes > 0L && (existing.totalBytes ?: 0L) > 0L -> ReplacementKind.AdoptPartial
    else -> ReplacementKind.Discard
}

/**
 * Bytes to show for an unfinished download whose partial file a new source adopts. The new transfer
 * keeps only the contiguous part of the file ([safeBytes]), so that is what it starts from; showing
 * the old, larger sum would make the number fall back once the transfer begins. When the safe length
 * is unknown or empty the old figure stays, because a replacement needs a positive count to be adopted.
 */
internal fun adoptedStartBytes(existingBytes: Long, safeBytes: Long?): Long {
    val existing = existingBytes.coerceAtLeast(0L)
    return if (safeBytes == null || safeBytes <= 0L) existing else minOf(existing, safeBytes)
}

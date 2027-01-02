package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import com.nuvio.app.core.logging.InAppLogger
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Play while a download is still running, from its own .part file as it grows ([localPartialSource]),
 * like a streaming service buffering ahead: only bytes inside the contiguous safe prefix are read
 * (parallel segments leave zero holes beyond it, so [DownloadItem.downloadedBytes] and the file
 * length overstate it) and the player waits at its end. A running download never plays from its
 * source URL or the internet: without a readable local prefix Play is simply not offered.
 */
internal object PartialPlayback {
    const val MIN_BYTES = 20L * 1024 * 1024

    /** Play is offered once 5% (1/20) and at least [MIN_BYTES] are contiguous from the start. */
    fun isPlayable(contiguousBytes: Long, totalBytes: Long?): Boolean {
        val total = totalBytes?.takeIf { it > 0L } ?: return false
        return contiguousBytes >= MIN_BYTES && contiguousBytes * 20L >= total
    }
}

/**
 * A download's .part file on disk. [finalUri] is where the finished file will be, and is what the
 * player is given as its URL: the finished file keeps working after the .part is renamed to it.
 */
internal data class PartialFileLocation(
    val partPath: String,
    val finalPath: String,
    val finalUri: String,
    val partSizeBytes: Long,
    /**
     * Bytes from 0 that are really downloaded, read fresh on every call. Segmented transfers write
     * parallel ranges in place, so the file can be longer than this and hold zero-filled holes:
     * a reader must stop at this offset, never at the file length.
     */
    val safeBytes: () -> Long = { partSizeBytes },
    /** Which ranges are on disk when several connections write the file; null when [safeBytes] is the whole story. */
    val coverage: (() -> ByteCoverage?)? = null, // fork:dl:partial-remote
    /** True when a range that is not on disk may be read from the download's source while playing. */
    val remoteFill: Boolean = false, // fork:dl:partial-remote
    /** Opens a reader on the file; null when it cannot be read. */
    val openReader: () -> GrowingFileReader? = { null },
)

/** A .part file that is still being written; the player follows it past its current end. */
internal class GrowingLocalFile(
    val partPath: String,
    val finalPath: String,
    val totalBytes: Long?,
    /** The contiguous prefix of [partPath] that is on disk, see [PartialFileLocation.safeBytes]. */
    val safeBytes: () -> Long,
    /** A new positional reader on the .part (or the finished file once it was renamed); null if unreadable. */
    val openReader: () -> GrowingFileReader?,
    /** True while the download writes to [partPath]; false once it is paused, stopped or done. */
    val isRunning: () -> Boolean,
    /**
     * Bytes a reader at [position] can take right now (0 means wait). The default is the end of the safe
     * prefix; a rolling seek cache answers from its window and learns the playhead from the call.
     */
    val availableAt: (position: Long) -> Long = { position -> safeBytes() - position },
    /** The ranges on disk, for a file several connections write; null when [availableAt] alone decides. */
    val coverage: (() -> ByteCoverage?)? = null, // fork:dl:partial-remote
    /** Opens the download's source for the ranges that are not on disk (play while downloading); null when there is none. */
    val openRemote: (() -> GrowingFileReader?)? = null, // fork:dl:partial-remote
    /** The download this file belongs to: its connections make room while the player reads from the source. fork:hotfix451 */
    val downloadId: String? = null,
) {
    private val reads = GrowingReadTracker()

    /**
     * The reader a player uses: the file's own, or (fork:hotfix451) for a download with no file on disk yet that can be
     * read from its source, one that holds nothing, so every byte comes from the source.
     */
    fun openReaderOrSourceOnly(): GrowingFileReader? = openReader() ?: if (openRemote != null) NoFileReader else null

    /**
     * A reader (ExoPlayer's data source, the loopback server) opens this file at [position]. Returns a watch
     * to call [GrowingReadWatch.firstByte] on when the first byte is handed out, or null unless the position
     * is behind what was read before: only a backward seek is logged.
     */
    fun opened(position: Long): GrowingReadWatch? = reads.opened(position, readableAt(position) > 0L)

    /** Bytes a reader at [position] can take from the file right now: up to the end of the range on disk that holds it. */
    fun readableAt(position: Long): Long = coverage?.invoke()?.runFrom(position) ?: availableAt(position) // fork:dl:partial-remote

    /** A reader handed out bytes up to [end]. */
    fun readTo(end: Long) = reads.readTo(end)
}

/** A reader on a file that is not there: holds nothing. */
internal object NoFileReader : GrowingFileReader {
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int = -1
    override fun close() = Unit
}

/** The furthest byte a file's readers have taken, to tell a backward seek from a read that moves on. */
internal class GrowingReadTracker {
    @kotlin.concurrent.Volatile
    private var furthest = 0L

    fun opened(position: Long, fromDisk: Boolean): GrowingReadWatch? =
        if (position < furthest) GrowingReadWatch(position, fromDisk, TimeSource.Monotonic.markNow()) else null

    fun readTo(end: Long) {
        if (end > furthest) furthest = end
    }
}

/** The log line of one backward seek: where it went and how long the first byte took. */
internal class GrowingReadWatch(private val position: Long, private val fromDisk: Boolean, private val started: TimeMark) {
    fun firstByte(reader: String) {
        InAppLogger.info(
            "SeekCache",
            "$reader: backward seek to byte $position, first byte after ${started.elapsedNow().inWholeMilliseconds} ms " +
                if (fromDisk) "(on disk)" else "(not on disk yet)",
        )
    }
}

internal data class PartialPlaySource(
    val url: String,
    val headers: Map<String, String>,
    val growing: GrowingLocalFile? = null,
)

/** Growing local files the player may be reading, by the URL the player was given. */
internal object GrowingLocalFiles {
    private val files = MutableStateFlow<Map<String, GrowingLocalFile>>(emptyMap())

    fun put(url: String, file: GrowingLocalFile) = files.update { it + (url to file) }

    fun remove(url: String) {
        files.update { it - url }
        GrowingFileServers.close(url)
    }

    /** Drops the entry of [url] once its download is done; a player already on it keeps its reader and server. */
    fun forget(url: String) = files.update { it - url }

    /** Stops the loopback server of [url] (its player is gone); a later player starts a new one. */
    fun release(url: String) = GrowingFileServers.close(url)

    fun forUrl(url: String): GrowingLocalFile? = files.value[url]

    /**
     * The libmpv URL for [url] when it is a growing file: a loopback HTTP server on this device
     * serves it with Range and the final size, and holds a read at the end of the downloaded
     * prefix until the download catches up, so libmpv buffers instead of reaching an end of file.
     * Null when it is not a growing file or the server cannot start.
     */
    fun mpvSource(url: String): String? {
        val file = forUrl(url) ?: return null
        return GrowingFileServers.mpvUrl(url, file)
    }
}

/**
 * A running or paused download plays from its own growing .part file when that file holds a safe
 * prefix that passes [PartialPlayback.isPlayable]; null means Play is not offered (never a URL fallback).
 */
internal fun DownloadItem.localPartialSource(
    location: PartialFileLocation?,
    isRunning: () -> Boolean = { false },
    awaitingTransfer: Boolean = false,
): PartialPlaySource? {
    if (extracting) return null
    // fork:hotfix451: with a source that serves ranges, an active download always plays (missing ranges come from the
    // source), even with no file on disk yet; without one the old rule stands (a safe prefix of 5%).
    val remoteCapable = isRemoteCapable()
    val place = location ?: (if (remoteCapable) remoteOnlyLocation() else null) ?: return null
    if (!hasPlayableStatus(remoteCapable && place.remoteFill)) return null
    // downloadedBytes counts every written byte, holes included; only the safe prefix is playable.
    // A background-session download has its bytes outside the .part until it is moved to the in-app
    // transfer: its reported progress stands in, and the loopback server holds reads until they land.
    // A source that serves ranges fills what is not on disk, so what was downloaded anywhere in the file counts.
    val remote = remoteCapable && place.remoteFill
    val playable = when {
        remote -> totalBytes?.let { it > 0L } == true // fork:hotfix451
        awaitingTransfer -> PartialPlayback.isPlayable(downloadedBytes, totalBytes)
        else -> PartialPlayback.isPlayable(place.safeBytes(), totalBytes)
    }
    if (!playable) return null
    return PartialPlaySource(
        url = place.finalUri,
        headers = emptyMap(),
        growing = GrowingLocalFile(
            partPath = place.partPath,
            finalPath = place.finalPath,
            totalBytes = totalBytes?.takeIf { it > 0L },
            safeBytes = place.safeBytes,
            openReader = place.openReader,
            isRunning = isRunning,
            coverage = place.coverage, // fork:dl:partial-remote
            openRemote = if (remote) remoteRangeOpener(sourceUrl, sourceHeaders) else null, // fork:dl:partial-remote
            downloadId = id, // fork:hotfix451
        ),
    )
}

/** fork:hotfix451: a download in any of these states may be played: running, waiting, paused, or failed with data kept. */
private fun DownloadItem.hasPlayableStatus(remote: Boolean): Boolean = when (status) {
    DownloadStatus.Downloading, DownloadStatus.Paused -> true
    DownloadStatus.Queued -> remote
    DownloadStatus.Failed -> remote && downloadedBytes > 0L
    DownloadStatus.Completed -> false
}

/**
 * fork:follow452: a download the platform runs in a background session (iOS) is played WITHOUT moving it to the in-app
 * transfer when its source serves ranges. The bytes a background task has fetched sit in a system temp file the app cannot
 * read until the task ends (URLSession download tasks deliver the file only in didFinishDownloadingToURL), and moving the
 * download drops them; so the player reads the .part prefix from disk and everything else from the source, and the session
 * carries on untouched. Other downloads keep the old rule (5% of the file, then the in-app transfer).
 */
internal fun DownloadItem.playsFromSourceInBackgroundSession(): Boolean = isRemoteCapable()

/** A plain http(s) link the player may read ranges of: not a torrent, not a loopback (cloud) address. */
private fun DownloadItem.isRemoteCapable(): Boolean =
    torrent == null && !isLoopbackDownloadUrl(sourceUrl) &&
        (sourceUrl.startsWith("http://", ignoreCase = true) || sourceUrl.startsWith("https://", ignoreCase = true))

/** fork:hotfix451: a download with no file on disk yet (queued, or paused before the first byte): every read is from the source. */
private fun DownloadItem.remoteOnlyLocation(): PartialFileLocation {
    val final = "/nuvio-remote/$id-$fileName"
    return PartialFileLocation(
        partPath = "$final.part",
        finalPath = final,
        finalUri = "file://$final",
        partSizeBytes = 0L,
        safeBytes = { 0L },
        coverage = { ByteCoverage.prefix(0L) },
        remoteFill = true,
        openReader = { null },
    )
}

/**
 * True when the local .part holds a playable safe prefix, the same test [localPartialSource] applies.
 * [downloadedBytes] counts holes, so it only rules items out cheaply before the file is consulted.
 * A running download the platform keeps in a background session (iOS) has no .part to consult yet:
 * it is offered once [downloadedBytes] passes the threshold, and Play moves it to the in-app transfer.
 */
internal fun DownloadItem.canPlayPartially(
    inBackgroundSession: () -> Boolean = { DownloadsPlatformDownloader.isBackgroundSessionTransfer(id) },
    location: () -> PartialFileLocation? = { DownloadsPlatformDownloader.partialFileLocation(fileName) },
): Boolean {
    if (extracting) return false
    if (status == DownloadStatus.Downloading && inBackgroundSession()) {
        // fork:follow452: a link plays from its source while the session keeps downloading, at any progress
        return if (playsFromSourceInBackgroundSession()) totalBytes?.let { it > 0L } == true else PartialPlayback.isPlayable(downloadedBytes, totalBytes)
    }
    val place = location()
    // fork:hotfix451: the 5% rule only guards a download that cannot be read from its source
    val remote = isRemoteCapable() && (place == null || place.remoteFill)
    if (!hasPlayableStatus(remote)) return false
    if (!remote && !PartialPlayback.isPlayable(downloadedBytes, totalBytes)) return false
    return localPartialSource(place) != null
}

/** Progress bucket that decides when [rememberCanPlayPartially] looks at the file again. */
internal fun partialPlayBucket(downloadedBytes: Long): Long = downloadedBytes / (4L * 1024 * 1024)

/**
 * [canPlayPartially] for composition: the file check can hit a document provider, so it runs off the
 * main thread and only again when the status or the progress bucket changes.
 */
@Composable
internal fun DownloadItem.rememberCanPlayPartially(): Boolean {
    val item = this
    return produceState(false, item.id, item.status, item.totalBytes, partialPlayBucket(item.downloadedBytes)) {
        value = withContext(Dispatchers.Default) { item.canPlayPartially() }
    }.value
}

internal fun DownloadsRepository.findPartialPlayableDownload(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): DownloadItem? {
    ensureLoaded()
    val normalizedVideoId = videoId?.trim().orEmpty()
    val normalizedParent = parentMetaId.trim()
    return uiState.value.items.firstOrNull { item ->
        val matches = if (normalizedVideoId.isNotBlank() && item.videoId == normalizedVideoId) {
            true
        } else {
            item.parentMetaId == normalizedParent &&
                item.seasonNumber == seasonNumber &&
                item.episodeNumber == episodeNumber
        }
        matches && item.canPlayPartially()
    }
}

package com.nuvio.app.features.downloads

import com.nuvio.app.core.logging.InAppLogger
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** One open HTTP response body. */
internal interface SeekCacheStream {
    val statusCode: Int

    fun header(name: String): String?

    /** Reads up to [length] bytes; -1 at the end of the body. */
    suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

internal interface SeekCacheSource {
    /** Opens the URL (asking for bytes from [rangeStart]), runs [block] on the response and closes it. */
    suspend fun <T> stream(rangeStart: Long, block: suspend (SeekCacheStream) -> T): T
}

internal class HttpSeekCacheSource(
    private val client: HttpClient,
    private val url: String,
    private val requestHeaders: Map<String, String>,
) : SeekCacheSource {
    override suspend fun <T> stream(rangeStart: Long, block: suspend (SeekCacheStream) -> T): T =
        client.prepareGet(url) {
            requestHeaders.forEach { (key, value) ->
                if (!key.equals("Range", true) && !key.equals("If-Range", true) && !key.equals("Accept-Encoding", true)) {
                    header(key, value)
                }
            }
            header("Accept-Encoding", "identity")
            header("Range", "bytes=$rangeStart-")
        }.execute { response ->
            val channel = response.bodyAsChannel()
            block(object : SeekCacheStream {
                override val statusCode: Int get() = response.status.value

                override fun header(name: String): String? = response.headers[name]

                override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    while (true) {
                        val read = channel.readAvailable(buffer, offset, length)
                        if (read != 0) return read
                    }
                }
            })
        }
}

internal data class SeekCacheState(
    /** End of the bytes on disk: from the start of the file for a full cache, the window's frontier for a rolling window. */
    val cachedBytes: Long = 0L,
    /** First byte on disk: 0 for a full cache, the window's low edge for a rolling window. */
    val lowBytes: Long = 0L,
    val totalBytes: Long = 0L,
    /** The whole file is on disk. */
    val complete: Boolean = false,
    /** The source stopped answering for good; what is on disk is all there will be. */
    val failed: Boolean = false,
    /** 0..1 while the stream reads through bytes it has already passed to reach a position; else null. */
    val catchUp: Float? = null,
) {
    val cachedFraction: Float get() = fractionOf(cachedBytes)
    val lowFraction: Float get() = fractionOf(lowBytes)

    private fun fractionOf(bytes: Long): Float = if (totalBytes > 0L) (bytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Streams a source that ignores Range once into a cache file and serves players from that file.
 *
 * The fetcher is the only writer. The player's reads go through [growingFile] (so ExoPlayer's
 * GrowingFileDataSource and the loopback GrowingFileServer for libmpv see an ordinary growing
 * file): every read tells the [SeekCacheWindow] where the playhead is, and the fetcher follows it.
 * A dropped or restarted stream is opened again from the start and read through up to where the
 * cache continues, the same catch-up the downloader does, with the last bytes compared.
 */
internal class SeekCacheSession(
    val url: String,
    val totalBytes: Long,
    val mode: SeekCacheMode,
    val contentType: String?,
    private val cacheFile: SeekCacheFile,
    private val source: SeekCacheSource,
    private val pollMs: Long = POLL_MS,
    private val maxFailures: Int = MAX_FAILURES,
) {
    private val lock = SynchronizedObject()
    private val window = SeekCacheWindow(
        total = totalBytes,
        capacity = (mode as? SeekCacheMode.Window)?.windowBytes ?: totalBytes,
    )
    private val _state = MutableStateFlow(SeekCacheState(totalBytes = totalBytes))
    val state: StateFlow<SeekCacheState> = _state.asStateFlow()

    @kotlin.concurrent.Volatile
    private var running = true

    @kotlin.concurrent.Volatile
    private var closed = false

    /** Set once a download took the file over; the player then reads the download's own .part. */
    @kotlin.concurrent.Volatile
    private var backing: GrowingLocalFile? = null
    private var claimed = false
    private var streamPosition = 0L

    /** The coroutine that fetches; cancelled by [close]. */
    @kotlin.concurrent.Volatile
    internal var job: Job? = null

    /** What players read: the cache, or the download that took it over. */
    val growingFile: GrowingLocalFile = GrowingLocalFile(
        partPath = cacheFile.path,
        finalPath = cacheFile.path,
        totalBytes = totalBytes,
        safeBytes = { backing?.safeBytes?.invoke() ?: synchronized(lock) { window.frontier } },
        openReader = { backing?.openReader?.invoke() ?: openRingReader() },
        isRunning = { backing?.isRunning?.invoke() ?: running },
        availableAt = { position ->
            val taken = backing
            if (taken != null) taken.safeBytes() - position else synchronized(lock) { window.request(position) }
        },
    )

    val view: SeekCacheView
        get() = _state.value.let { SeekCacheView(mode, it.complete, it.cachedFraction, it.lowFraction) }

    /**
     * The duration of the video is known: a rolling window keeps two minutes of it behind the playhead
     * (see [SeekCacheWindow.backBytesFor]). A full cache keeps everything and needs nothing.
     */
    fun durationKnown(durationMs: Long) {
        if (mode !is SeekCacheMode.Window || durationMs <= 0L) return
        val back = synchronized(lock) {
            SeekCacheWindow.backBytesFor(window.capacity, totalBytes, durationMs).also { window.keepBack(it) }
        }
        InAppLogger.info("SeekCache", "window keeps $back bytes behind the playhead (two minutes of $totalBytes bytes over $durationMs ms)")
    }

    private fun openRingReader(): GrowingFileReader? {
        val inner = cacheFile.openReader() ?: return null
        return object : GrowingFileReader {
            override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
                val segment = ringSegments(offset, length, window.capacity).first()
                val read = inner.readAt(segment.fileOffset, buffer, bufferOffset, segment.length)
                // The fetcher may have overwritten the bytes while they were read.
                return if (read > 0 && synchronized(lock) { window.low } > offset) -1 else read
            }

            override fun close() = inner.close()
        }
    }

    /** Runs the first stream (already open) and every reopening after it, until the file is cached or the session ends. */
    suspend fun run(first: SeekCacheStream) {
        try {
            runLoop(pump(first))
        } finally {
            running = false
        }
    }

    /**
     * Pumps the already open [first] stream only, remembering how it ended. The caller returns from the
     * request that produced it (closing that connection) and then calls [continueRun], so a reopening does
     * not leave the first response open and unread next to the new one.
     */
    suspend fun pumpFirst(first: SeekCacheStream) {
        try {
            firstOutcome = pump(first)
        } catch (error: Throwable) {
            running = false
            throw error
        }
    }

    /** Carries on after [pumpFirst]: every reopening until the file is cached or the session ends. */
    suspend fun continueRun() {
        try {
            runLoop(firstOutcome ?: PumpOutcome.Reopen)
        } finally {
            running = false
        }
    }

    private var firstOutcome: PumpOutcome? = null

    private suspend fun runLoop(initial: PumpOutcome) {
        var failures = 0
        var outcome = initial
        while (true) {
            when (outcome) {
                is PumpOutcome.Finished -> break
                is PumpOutcome.Reopen -> failures = 0
                is PumpOutcome.Failed -> {
                    InAppLogger.warn("SeekCache", "stream failed after ${synchronized(lock) { window.frontier }} bytes: ${outcome.message}")
                    failures = if (outcome.madeProgress) 1 else failures + 1
                    if (failures >= maxFailures) {
                        _state.update { it.copy(failed = true) }
                        break
                    }
                    delay(RETRY_DELAY_MS * failures)
                }
            }
            if (closed) break
            outcome = try {
                source.stream(0L) { stream -> pump(stream) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                PumpOutcome.Failed(error.message ?: error::class.simpleName.orEmpty(), madeProgress = false)
            }
        }
    }

    private sealed interface PumpOutcome {
        data object Finished : PumpOutcome

        data object Reopen : PumpOutcome

        class Failed(val message: String, val madeProgress: Boolean) : PumpOutcome
    }

    private suspend fun pump(stream: SeekCacheStream): PumpOutcome {
        val startFrontier = synchronized(lock) { window.frontier }
        if (stream.statusCode !in 200..299) return PumpOutcome.Failed("HTTP ${stream.statusCode}", madeProgress = false)
        val length = stream.header("Content-Length")?.toLongOrNull()
        if (length != null && length != totalBytes) {
            // Another file under the same link: what is cached is useless.
            resetWindow("size changed from $totalBytes to $length")
            return PumpOutcome.Failed("size changed from $totalBytes to $length", madeProgress = false)
        }
        // A server that suddenly honours Range answers 206 from 0, which reads the same as a 200.
        val buffer = ByteArray(CHUNK_BYTES)
        streamPosition = 0L
        var reader: GrowingFileReader? = null
        try {
            while (true) {
                if (closed) return PumpOutcome.Finished
                val step = nextStep()
                _state.value = snapshot()
                when (step) {
                    FetchStep.Done -> return PumpOutcome.Finished
                    FetchStep.Reopen -> return PumpOutcome.Reopen
                    FetchStep.Wait -> delay(pollMs)
                    is FetchStep.Discard -> {
                        val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), step.bytes).toInt())
                        if (read < 0) return failed("body ended at $streamPosition", startFrontier)
                        if (!tailMatches(buffer, read, reader ?: cacheFile.openReader().also { reader = it })) {
                            resetWindow("the source serves different bytes now")
                            return PumpOutcome.Failed("the source serves different bytes now", madeProgress = false)
                        }
                        streamPosition += read
                    }
                    is FetchStep.Store -> {
                        val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), step.bytes).toInt())
                        if (read < 0) return failed("body ended at $streamPosition", startFrontier)
                        val kept = synchronized(lock) {
                            if (claimed || closed) {
                                false
                            } else {
                                ringSegments(window.frontier, read, window.capacity).fold(0) { done, segment ->
                                    cacheFile.writeAt(segment.fileOffset, buffer, done, segment.length)
                                    done + segment.length
                                }
                                window.stored(read)
                                true
                            }
                        }
                        if (!kept) return PumpOutcome.Finished
                        streamPosition += read
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return failed(error.message ?: error::class.simpleName.orEmpty(), startFrontier)
        } finally {
            reader?.close()
        }
    }

    /** Asks the window for the next fetch step, logging every time that moved the cached range. */
    private fun nextStep(): FetchStep {
        var before = 0L to 0L
        var after = 0L to 0L
        var playhead = 0L
        val step = synchronized(lock) {
            before = window.low to window.frontier
            val next = if (claimed) FetchStep.Done else window.nextStep(streamPosition)
            after = window.low to window.frontier
            playhead = window.playhead
            next
        }
        val dropped = before.second - before.first
        when {
            before != after && step == FetchStep.Reopen ->
                InAppLogger.info("SeekCache", "window reopened from 0 for a seek back to byte $playhead: restarts at ${after.second}, discarded $dropped cached bytes (were [${before.first}, ${before.second}))")
            before != after ->
                InAppLogger.info("SeekCache", "window skipped ahead for byte $playhead: moves to ${after.second}, discarded $dropped cached bytes (were [${before.first}, ${before.second}))")
            step == FetchStep.Reopen ->
                InAppLogger.info("SeekCache", "stream reopened from 0: it was ahead of the frontier at ${before.second}")
        }
        return step
    }

    /** Drops everything cached because the source turned out to serve other bytes. */
    private fun resetWindow(reason: String) {
        val dropped = synchronized(lock) {
            (window.frontier - window.low).also { window.reset() }
        }
        InAppLogger.warn("SeekCache", "cache reset ($reason): discarded $dropped bytes")
    }

    private fun failed(message: String, startFrontier: Long) =
        PumpOutcome.Failed(message, madeProgress = synchronized(lock) { window.frontier } > startFrontier)

    /**
     * While reading through bytes already cached, compares the last [RESUME_PROBE_BYTES] before the
     * frontier with the disk, so a link that now serves other bytes is noticed. True when they match.
     */
    private fun tailMatches(chunk: ByteArray, count: Int, reader: GrowingFileReader?): Boolean {
        val (frontier, low) = synchronized(lock) { window.frontier to window.low }
        val tailStart = maxOf(low, frontier - RESUME_PROBE_BYTES)
        val from = maxOf(streamPosition, tailStart)
        val to = minOf(streamPosition + count, frontier)
        if (from >= to || reader == null) return true
        val local = ByteArray((to - from).toInt())
        var filled = 0
        while (filled < local.size) {
            val segment = ringSegments(from + filled, local.size - filled, window.capacity).first()
            val read = reader.readAt(segment.fileOffset, local, filled, segment.length)
            if (read <= 0) return true
            filled += read
        }
        return local.contentEquals(chunk.copyOfRange((from - streamPosition).toInt(), (to - streamPosition).toInt()))
    }

    private fun snapshot(): SeekCacheState = synchronized(lock) {
        SeekCacheState(
            cachedBytes = window.frontier,
            lowBytes = window.low,
            totalBytes = totalBytes,
            complete = window.isComplete,
            failed = _state.value.failed,
            catchUp = window.catchUpFraction(streamPosition),
        )
    }

    /**
     * Hands the cache file to the download [fileName]: the fetcher stops, the file becomes that
     * download's .part and players go on reading it there. Only a cache that keeps the whole file can
     * be handed over. Returns the bytes the download starts with, or null when it was not possible.
     */
    fun handOver(fileName: String, isDownloading: () -> Boolean): Long? = synchronized(lock) {
        if (mode != SeekCacheMode.Full || claimed || closed || _state.value.failed) return null
        val bytes = window.frontier
        if (bytes <= 0L) return null
        claimed = true
        if (!cacheFile.moveToDownloadPart(fileName)) {
            claimed = false
            return null
        }
        val location = DownloadsPlatformDownloader.partialFileLocation(fileName)
        if (location != null) {
            backing = GrowingLocalFile(
                partPath = location.partPath,
                finalPath = location.finalPath,
                totalBytes = totalBytes,
                safeBytes = location.safeBytes,
                openReader = location.openReader,
                isRunning = isDownloading,
            )
        }
        running = false
        bytes
    }

    /** Ends the session; the cache file is deleted unless a download took it over. */
    fun close() {
        job?.cancel()
        // Closing under the lock keeps a fetcher write that is in flight from touching a closed file.
        synchronized(lock) {
            closed = true
            cacheFile.close()
            if (!claimed) cacheFile.delete()
        }
    }

    companion object {
        const val POLL_MS = 100L
        const val CHUNK_BYTES = 64 * 1024
        const val MAX_FAILURES = 4
        const val RETRY_DELAY_MS = 1_000L
    }
}

/** Sessions of the sources playing now, by the URL the player was given. */
internal object SeekCaches {
    private val lock = SynchronizedObject()
    private val sessions = HashMap<String, SeekCacheSession>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val PROBE_TIMEOUT_MS = 8_000L

    /** A cache for [url] that is still being filled: the player must not seek for an index at the end of the file. */
    fun isGrowing(url: String): Boolean = session(url)?.state?.value?.complete == false

    fun session(url: String): SeekCacheSession? = synchronized(lock) { sessions[url] }

    /**
     * Opens [url] and, when its server ignores Range and the setting and free space allow, starts caching it
     * and registers it as a growing file under [url] so the player reads the cache. Returns the session, or
     * null when [url] should just be played as it is. Takes one round trip, except on an origin already known
     * to serve ranges, which is not probed at all; the connection that answers is
     * the one the cache goes on reading, so nothing is fetched twice.
     */
    suspend fun prepare(
        url: String,
        headers: Map<String, String>,
        setting: SeekCacheSetting,
        client: () -> HttpClient = SeekCachePlatform::httpClient,
    ): SeekCacheSession? {
        if (setting == SeekCacheSetting.Off || !(url.startsWith("http://", true) || url.startsWith("https://", true))) return null
        session(url)?.let { return it }
        // Known to serve ranges: nothing to cache, so no probe and no wait before playing.
        if (rangeOrigins.isRangeCapable(url)) return null
        val registered = CompletableDeferred<SeekCacheSession?>()
        val job = scope.launch {
            var session: SeekCacheSession? = null
            try {
                HttpSeekCacheSource(client(), url, headers).let { source ->
                    source.stream(0L) { first ->
                        rangeVerdict(first.statusCode, first.header("Accept-Ranges"), first.header("Content-Range"))
                            ?.let { rangeOrigins.record(url, it) }
                        session = open(url, headers, setting, source, first)
                        session?.job = coroutineContext[Job]
                        registered.complete(session)
                        session?.pumpFirst(first)
                    }
                    // The first response is closed by now; any reopening uses its own connection.
                    session?.continueRun()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                InAppLogger.info("SeekCache", "probe failed: ${error.message}")
            } finally {
                registered.complete(null)
            }
        }
        val session = try {
            withTimeoutOrNull(PROBE_TIMEOUT_MS) { registered.await() }
        } catch (cancelled: CancellationException) {
            job.cancel()
            release(url)
            throw cancelled
        }
        // A probe that did not answer in time must not start caching behind a player that already plays the URL.
        if (session == null) job.cancel()
        return session
    }

    private fun open(
        url: String,
        headers: Map<String, String>,
        setting: SeekCacheSetting,
        source: SeekCacheSource,
        first: SeekCacheStream,
    ): SeekCacheSession? {
        val length = noRangeLength(first.statusCode, first.header("Accept-Ranges"), first.header("Content-Range"),
            first.header("Content-Length"), first.header("Content-Type")) ?: return null
        val mode = decideSeekCache(setting, length, SeekCachePlatform.freeBytes())
        if (mode == SeekCacheMode.None) return null
        val file = SeekCachePlatform.create("seekcache-${url.hashCode().toUInt().toString(16)}-${length}") ?: return null
        val session = SeekCacheSession(url, length, mode, first.header("Content-Type"), file, source)
        synchronized(lock) { sessions[url] = session }
        GrowingLocalFiles.put(url, session.growingFile)
        InAppLogger.info("SeekCache", "caching $length bytes as $mode")
        return session
    }

    /** Stops caching [url] (its player is gone) and deletes the file unless a download took it over. */
    fun release(url: String) {
        val session = synchronized(lock) { sessions.remove(url) } ?: return
        session.close()
        GrowingLocalFiles.remove(url)
    }

    /**
     * A download of [sourceUrl] named [fileName] is queued: if its source is being cached in full, the
     * cache file becomes the start of that download. Returns the adopted bytes and the file size.
     */
    fun claimForDownload(sourceUrl: String, fileName: String, isDownloading: () -> Boolean): Pair<Long, Long>? {
        val session = session(sourceUrl) ?: return null
        val bytes = session.handOver(fileName, isDownloading) ?: return null
        return bytes to session.totalBytes
    }
}

/**
 * The size of the file when a response shows a server that ignores Range and sends a known length: a 200
 * without `Accept-Ranges: bytes` and `Content-Range`, with a `Content-Length` and a media content type.
 * Null for anything else (a range-capable server, a page, a stream of unknown length).
 */
internal fun noRangeLength(
    statusCode: Int,
    acceptRanges: String?,
    contentRange: String?,
    contentLength: String?,
    contentType: String?,
): Long? {
    if (statusCode != 200) return null
    if (responseSupportsRanges(statusCode, acceptRanges, contentRange)) return null
    if (looksLikePageContentType(contentType)) return null
    return contentLength?.trim()?.toLongOrNull()?.takeIf { it > 0L }
}

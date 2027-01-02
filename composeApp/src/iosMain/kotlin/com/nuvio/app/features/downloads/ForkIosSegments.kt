@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.nuvio.app.features.downloads

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.fork.ForkDownloadHooks
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.valueForHTTPHeaderField
import platform.darwin.NSObject
import platform.posix.FILE
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fseek
import platform.posix.fwrite
import platform.posix.truncate

/** The ranges that are on disk for downloads the in-app segmented transfer is writing, by destination file name. */
internal object IosSegmentRegistry {
    private val lock = SynchronizedObject()
    private val providers = HashMap<String, () -> ByteCoverage>()

    fun put(fileName: String, provider: () -> ByteCoverage) = synchronized(lock) { providers[fileName] = provider }

    fun remove(fileName: String) = synchronized(lock) { providers.remove(fileName) }

    /** Null when no segmented transfer is writing [fileName]: the .part length is then its contiguous prefix. */
    fun coverage(fileName: String): ByteCoverage? = synchronized(lock) { providers[fileName] }?.invoke()
}

/**
 * The in-app segmented transfer of 4.4.1. Limits: it runs only while the app is in front (a hand-off to the background
 * session cuts the file back to its prefix and one connection continues), and NSURLSession may carry the segments over
 * one HTTP/2 connection when the server offers it, which gives less than the Android speed-up (notes: DL-441.md).
 */
internal object ForkIosSegments {
    private fun markerOf(tempPath: String) = "$tempPath.segmented"

    /** A segmented run the app did not get to clean up (killed) left holes in the file: that partial cannot be continued. */
    fun discardInterruptedRun(tempPath: String) {
        val manager = NSFileManager.defaultManager
        if (!manager.fileExistsAtPath(markerOf(tempPath))) return
        manager.removeItemAtPath(tempPath, null)
        manager.removeItemAtPath(markerOf(tempPath), null)
    }

    /**
     * Downloads the file in parallel ranges written in place into [tempPath], like aria2 with `--split`
     * (https://aria2.github.io/manual/en/html/aria2c.html). Returns the result of a whole file, or null when the
     * link does not qualify or the run ended early; the file is then cut back to its contiguous prefix and the
     * ordinary single connection carries on from there.
     */
    suspend fun tryRun(
        request: DownloadPlatformRequest,
        tempPath: String,
        resumeFromBytes: Long,
        validator: String?,
        cellular: Boolean,
        roomFor: (totalBytes: Long, startBytes: Long) -> Boolean,
        timeoutSeconds: Double,
        onProgress: (Long, Long?) -> Unit,
        sizeOf: () -> Long?,
    ): IosDownloadResult? {
        val url = request.sourceUrl
        if (request.item.torrent != null || request.item.resumeFromFileName != null) return null
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        if (isLoopbackDownloadUrl(url)) return null
        val known = request.item.totalBytes?.takeIf { it > 0L }
        if (known != null && known < SEGMENTED_MIN_TOTAL_BYTES) return null
        // One small Range request: the size, and proof that the server honours Range.
        val total = withContext(Dispatchers.Default) { ForkDownloadHooks.probeRangeTotal(url, request.sourceHeaders) } ?: return null
        if (total < SEGMENTED_MIN_TOTAL_BYTES || (known != null && known != total)) return null
        if (resumeFromBytes > 0L && (validator == null && sizeOf() != resumeFromBytes)) return null
        if (!roomFor(total, resumeFromBytes)) return null
        // fork:hosts:limit: what this host took before caps the connections; one connection is the ordinary path
        DownloadsSettingsRepository.ensureLoaded()
        val setting = DownloadsSettingsRepository.connections.value
        if (setting.count == 1) return null // "1": no parallel ranges
        val wanted = setting.maxConnections
        val hostShare = AdaptiveHostLimits.allowed(url, wanted)
        if (hostShare < 2) return null
        val lease = ForkDownloadHooks.hostBudget.lease(url, hostShare)
        val plan = planDownloadSegments(resumeFromBytes, total, maxParts = lease.count)
        if (plan.isEmpty()) {
            lease.release()
            return null
        }
        InAppLogger.info("Downloads/iOS", "segmented transfer of ${request.destinationFileName}: ${plan.size} connections from byte ${resumeFromBytes} of $total")
        val runner = IosSegmentRunner(
            url = url,
            headers = request.sourceHeaders,
            tempPath = tempPath,
            segments = plan,
            downloadId = request.item.id,
            from = resumeFromBytes,
            total = total,
            validator = if (resumeFromBytes > 0L) validator else null,
            allowsCellular = cellular,
            timeoutSeconds = timeoutSeconds,
            onProgress = onProgress,
            ramp = if (setting.count == null) RampPlanner(AdaptiveHostLimits.bestFor(url) ?: 1, plan.size) else null, // fork:hosts:ramp
        )
        IosSegmentRegistry.put(request.destinationFileName, runner::coverage)
        NSFileManager.defaultManager.createFileAtPath(markerOf(tempPath), null, null)
        val failure = try {
            runner.run()
        } finally {
            IosSegmentRegistry.remove(request.destinationFileName)
            NSFileManager.defaultManager.removeItemAtPath(markerOf(tempPath), null)
            lease.release()
        }
        if (failure != null) {
            InAppLogger.warn("Downloads/iOS", "segmented transfer stopped (${InAppLogger.redactUrlsIn(failure.message.orEmpty())}); one connection continues from the prefix")
            return null
        }
        if (sizeOf() != total) {
            NSFileManager.defaultManager.removeItemAtPath(tempPath, null)
            return null
        }
        if (runner.hostRefusals == 0) AdaptiveHostLimits.clean(url, plan.size, wanted) // fork:hosts:limit
        return IosDownloadResult(statusCode = 200, contentRange = null, contentLength = total)
    }
}

private const val SEGMENT_MAX_TRIES = 5 // aria2 --max-tries default 5
private const val SEGMENT_PROGRESS_INTERVAL_SECONDS = 0.5

/** A segment could not be fetched; [retryable] marks a busy server or a lost connection that a later try can cure. */
private class SegmentFailure(message: String, val retryable: Boolean, val hostRefusal: Boolean = false) : Exception(message)

/**
 * One range of the file per data task, each written in place at its own offset. A segment that fails is asked
 * again from its own offset with a growing wait (up to [SEGMENT_MAX_TRIES] tries); when a segment cannot be
 * fetched at all (refused Range, 403, ...) the whole run stops so the caller falls back to fewer connections.
 */
private class IosSegmentRunner(
    private val url: String,
    private val headers: Map<String, String>,
    private val tempPath: String,
    private val segments: List<DownloadSegment>,
    private val downloadId: String,
    private val from: Long,
    private val total: Long,
    private val validator: String?,
    private val allowsCellular: Boolean,
    private val timeoutSeconds: Double,
    private val onProgress: (Long, Long?) -> Unit,
    private val ramp: RampPlanner? = null,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val lock = NSLock()
    private val done = LongArray(segments.size)
    private val files = arrayOfNulls<CPointer<FILE>>(segments.size)
    private val tries = IntArray(segments.size)
    private val refused = arrayOfNulls<SegmentFailure>(segments.size)
    private val finished = BooleanArray(segments.size)
    private val taskIndex = HashMap<ULong, Int>()
    private val tasks = arrayOfNulls<NSURLSessionDataTask>(segments.size)
    // fork:follow452: player-first, like the Android segments: a pause per 64 KB while the player reads the source
    private val pacers = Array(segments.size) { YieldPacer { StreamingPriority.downloadShouldYield(downloadId) } }
    private val completion = CompletableDeferred<Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stopped = false

    // fork:hosts:gate: how many segments may hold a connection at once; a refusal from the host halves it
    private var allowed = ramp?.current ?: segments.size
    private var running = 0
    private val pending = ArrayList<Int>()
    private var lastShrinkAt = 0.0
    var hostRefusals = 0
        private set
    private var session: NSURLSession? = null
    private var lastProgressAt = 0.0

    fun coverage(): ByteCoverage {
        lock.lock()
        val snapshot = done.toList()
        lock.unlock()
        return segmentCoverage(segments, snapshot)
    }

    /** Null when every byte was fetched; otherwise why it stopped. The file is cut back to its prefix in that case. */
    suspend fun run(): Throwable? {
        var success = false
        try {
            // The segments are written in place: the file has to exist before they open it.
            fopen(tempPath, "ab")?.let { fclose(it) }
            val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
                timeoutIntervalForRequest = timeoutSeconds
                timeoutIntervalForResource = 24.0 * 60.0 * 60.0
                waitsForConnectivity = true
                // The system default is 6 connections per host; every segment needs its own.
                HTTPMaximumConnectionsPerHost = segments.size.toLong()
            }
            val created = NSURLSession.sessionWithConfiguration(
                configuration = configuration,
                delegate = this,
                delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
            )
            session = created
            onProgress(from, total)
            ramp?.let { planner -> scope.launch { rampLoop(planner) } } // fork:hosts:ramp
            for (index in segments.indices) startSegment(index)
            completion.await()
            success = true
            return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return error
        } finally {
            teardown()
            if (!success) cutBackToPrefix()
            scope.cancel()
        }
    }

    private fun startSegment(index: Int) {
        val current = session ?: return
        lock.lock()
        val position = segments[index].start + done[index]
        val skip = stopped
        val waits = !skip && running >= allowed
        if (waits && index !in pending) pending.add(index)
        if (!skip && !waits) running += 1
        lock.unlock()
        if (skip || waits) return
        val request = NSMutableURLRequest(
            uRL = NSURL(string = url),
            cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
            timeoutInterval = timeoutSeconds,
        )
        request.setHTTPMethod("GET")
        request.setAllowsCellularAccess(allowsCellular)
        downloadRequestHeaders(headers).forEach { (key, value) -> // fork:hosts:headers
            if (!key.equals("Range", true) && !key.equals("If-Range", true) && !key.equals("Accept-Encoding", true)) {
                request.setValue(value, forHTTPHeaderField = key)
            }
        }
        request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
        request.setValue("bytes=$position-${segments[index].endInclusive}", forHTTPHeaderField = "Range")
        validator?.let { request.setValue(it, forHTTPHeaderField = "If-Range") }
        val task = current.dataTaskWithRequest(request)
        lock.lock()
        tasks[index] = task
        taskIndex[task.taskIdentifier] = index
        lock.unlock()
        task.resume()
    }

    private fun indexOf(task: NSURLSessionTask): Int? {
        lock.lock()
        val index = taskIndex[task.taskIdentifier]
        lock.unlock()
        return index
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val index = indexOf(dataTask)
        if (index == null) {
            completionHandler(0L)
            return
        }
        val http = didReceiveResponse as? NSHTTPURLResponse
        val status = http?.statusCode?.toInt() ?: 0
        val range = http?.valueForHTTPHeaderField("Content-Range")?.let(::parseSegmentContentRangeStart)
        val position = segments[index].start + done[index]
        val type = http?.valueForHTTPHeaderField("Content-Type")
        val refusal: SegmentFailure? = when {
            isHostRefusalStatus(status) -> SegmentFailure("HTTP $status", retryable = true, hostRefusal = true) // fork:hosts:refusal
            status in 500..599 -> SegmentFailure("HTTP $status", retryable = true)
            status != 206 -> SegmentFailure("the server did not honour the range request (HTTP $status)", retryable = false)
            range != position -> SegmentFailure("the server returned a different range", retryable = false)
            looksLikePageContentType(type) -> SegmentFailure("the server answered with a page, not media", retryable = false)
            else -> null
        }
        if (refusal != null) {
            lock.lock()
            refused[index] = refusal
            lock.unlock()
            completionHandler(0L)
            return
        }
        lock.lock()
        try {
            if (!stopped && files[index] == null) {
                val file = fopen(tempPath, "r+b")
                if (file != null) {
                    fseek(file, position, SEEK_SET)
                    files[index] = file
                } else {
                    refused[index] = SegmentFailure("could not open the partial file", retryable = false)
                }
            }
        } finally {
            lock.unlock()
        }
        completionHandler(if (refused[index] == null) 1L else 0L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        val index = indexOf(dataTask) ?: return
        var cancel = false
        var pause = 0L
        lock.lock()
        try {
            val file = files[index]
            if (stopped || file == null) return
            val room = segments[index].length - done[index]
            val count = minOf(didReceiveData.length.toLong(), room)
            if (count > 0L) {
                val wrote = fwrite(didReceiveData.bytes, 1.convert(), count.convert(), file).toLong()
                if (wrote != count) {
                    refused[index] = SegmentFailure("could not write the partial file", retryable = false)
                    cancel = true
                } else {
                    fflush(file)
                    done[index] += count
                    tries[index] = 0
                    pause = pacers[index].pauseAfter(count.toInt())
                }
            }
        } finally {
            lock.unlock()
        }
        if (cancel) {
            dataTask.cancel()
        } else {
            reportProgress()
            if (pause > 0L) {
                // A suspended task takes no more data off the wire (NSURLSessionTask.suspend), so the connection backs off.
                dataTask.suspend()
                scope.launch {
                    delay(pause)
                    dataTask.resume()
                }
            }
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        val index = indexOf(task) ?: return
        lock.lock()
        running = (running - 1).coerceAtLeast(0)
        lock.unlock()
        scope.launch { startPending() }
        lock.lock()
        files[index]?.let { fclose(it) }
        files[index] = null
        taskIndex.remove(task.taskIdentifier)
        val refusal = refused[index]
        val complete = done[index] >= segments[index].length
        val isStopped = stopped
        lock.unlock()
        if (isStopped) return
        if (refusal != null) {
            lock.lock()
            refused[index] = null
            lock.unlock()
            return retryOrFail(index, refusal)
        }
        if (didCompleteWithError != null) {
            val cancelled = didCompleteWithError.domain == NSURLErrorDomain && didCompleteWithError.code == NSURLErrorCancelled
            if (cancelled) return
            val drop = didCompleteWithError.domain == NSURLErrorDomain && isRetryableNetworkErrorCode(didCompleteWithError.code)
            return retryOrFail(index, SegmentFailure(didCompleteWithError.localizedDescription, retryable = drop))
        }
        if (!complete) return retryOrFail(index, SegmentFailure("the segment ended before all its bytes arrived", retryable = true))
        lock.lock()
        finished[index] = true
        val all = finished.all { it }
        lock.unlock()
        if (all) completion.complete(Unit)
    }

    /** Asks for the rest of a segment again after a wait, or stops the whole run when it cannot be fetched. */
    private fun retryOrFail(index: Int, failure: SegmentFailure) {
        lock.lock()
        tries[index] += 1
        val attempt = tries[index]
        if (failure.hostRefusal) {
            // fork:hosts:refusal: fewer connections at once (once per burst), a longer wait, the original link again
            hostRefusals += 1
            val now = NSDate().timeIntervalSince1970
            if (allowed > 1 && now - lastShrinkAt >= 2.0) {
                lastShrinkAt = now
                val before = allowed
                allowed = (allowed / 2).coerceAtLeast(1)
                AdaptiveHostLimits.refused(url, before)
            }
        }
        lock.unlock()
        if (!failure.retryable || attempt >= SEGMENT_MAX_TRIES) {
            completion.completeExceptionally(failure)
            return
        }
        scope.launch {
            delay(if (failure.hostRefusal) refusalBackoffMillis(attempt) else 1_000L * attempt)
            startSegment(index)
        }
    }

    /** Auto connections: a speed sample every two seconds; climbs while the total speed rises, stops at a refusal. */
    private suspend fun rampLoop(planner: RampPlanner) {
        var sampledBytes = from
        while (true) {
            delay(2_000L)
            lock.lock()
            val now = from + done.sum()
            val shrunk = allowed < planner.current
            val count = allowed
            lock.unlock()
            if (shrunk) planner.stopAt(count)
            val target = planner.onSample((now - sampledBytes).toDouble() / 2.0)
            sampledBytes = now
            if (target != null) {
                lock.lock()
                allowed = target
                lock.unlock()
                startPending()
            }
            if (planner.settled) {
                AdaptiveHostLimits.rememberBest(url, planner.best)
                return
            }
        }
    }

    /** Starts the segments that waited for a free connection, as many as the current share allows. */
    private fun startPending() {
        while (true) {
            lock.lock()
            val next = if (!stopped && running < allowed && pending.isNotEmpty()) pending.removeAt(0) else null
            lock.unlock()
            startSegment(next ?: return)
        }
    }

    private fun reportProgress() {
        val now = NSDate().timeIntervalSince1970
        if (now - lastProgressAt < SEGMENT_PROGRESS_INTERVAL_SECONDS) return
        lastProgressAt = now
        lock.lock()
        val received = from + done.sum()
        lock.unlock()
        onProgress(received, total)
    }

    private fun teardown() {
        lock.lock()
        stopped = true
        val running = tasks.filterNotNull()
        lock.unlock()
        running.forEach { it.cancel() }
        session?.invalidateAndCancel()
        session = null
        lock.lock()
        for (index in files.indices) {
            files[index]?.let { fclose(it) }
            files[index] = null
        }
        lock.unlock()
    }

    /** What a resume or the single connection continues from: the file up to its first unfinished segment. */
    private fun cutBackToPrefix() {
        lock.lock()
        val prefix = contiguousSegmentPrefix(segments, done.copyOf(), from)
        lock.unlock()
        truncate(tempPath, prefix)
    }
}

private fun parseSegmentContentRangeStart(value: String): Long? =
    Regex("bytes (\\d+)-\\d+/(\\d+|\\*)").matchEntire(value.trim())?.groupValues?.get(1)?.toLongOrNull()

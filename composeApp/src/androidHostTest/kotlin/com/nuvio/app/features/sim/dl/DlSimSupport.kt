package com.nuvio.app.features.sim.dl

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/*
 * The downloads and archives simulation harness (SIM-ALL-SPEC part B). Nuvio's real download code (the scheduler's execute,
 * transferAndroidDownload, the store) and archive code (sniffer, zip reader, stream mappers, the loopback Range proxy,
 * entry fetch, play-while-extracting) run against a local HTTP server written here and against archives the CI script
 * generated (.github/scripts/ci-dl-sim-fixtures.sh). CI writes build/dl-sim/env.properties; without that file every sim
 * test is skipped, so the normal Check run is not affected.
 */

/** Where the CI script put the fixtures; null means the simulation is not configured. */
internal object DlEnv {
    private val props: Properties? = run {
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "build/dl-sim/env.properties") }
            .firstOrNull { it.isFile }
        file?.let { f -> Properties().also { p -> f.inputStream().use { s -> p.load(s) } } }
    }

    val configured: Boolean get() = props != null
    val dir: File get() = File(props!!.getProperty("dir"))
    val reportFile: File? get() = props?.getProperty("report")?.let { File(it) }

    /** Measured numbers (speeds, percentages) the sim prints into the log and the job summary. */
    val numbersFile: File? get() = props?.getProperty("numbers")?.let { File(it) }

    fun fx(name: String): File = File(dir, name).also { check(it.exists()) { "fixture missing: $name" } }
}

/**
 * A scenario that fails on the current code. The body must fail with an assertion; the test then passes and the line goes
 * to the report (and SIM-B.md). When the body passes the bug is fixed: the test fails to say the marker has to go, so a
 * fixed bug cannot stay hidden behind its marker.
 */
internal object DlKnownBug {
    fun expect(id: String, cause: String, body: () -> Unit) {
        val failure = try {
            body()
            null
        } catch (e: AssertionError) {
            e
        }
        if (failure == null) {
            throw AssertionError("KnownBug $id no longer reproduces ($cause): remove the DlKnownBug wrapper and its line in SIM-B.md")
        }
        val line = "KNOWNBUG $id reproduces | $cause | ${failure.message?.lineSequence()?.firstOrNull().orEmpty()}"
        println(line)
        DlEnv.reportFile?.appendText(line + "\n")
    }
}

// ---- content the server serves --------------------------------------------------------------------------------------

internal interface SimContent {
    val length: Long

    /** Reads up to [count] bytes at [position]; returns the count read. */
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int
}

/** Bytes that are a pure function of the position: any size without storing it, and a file is checked against it. */
internal class PatternContent(override val length: Long, private val seed: Int = 5) : SimContent {
    fun byteAt(position: Long): Byte = when (position) {
        0L -> 0x1A
        1L -> 0x45
        2L -> 0xDF.toByte()
        3L -> 0xA3.toByte()
        else -> ((position * 131 + (position shr 9) * 7 + seed) and 0xFF).toByte()
    }

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= length) return -1
        val n = minOf(count.toLong(), length - position).toInt()
        for (i in 0 until n) buffer[offset + i] = byteAt(position + i)
        return n
    }

    /** First difference between [file] and this content, or null when the file is exactly this content. */
    fun firstDifference(file: File): String? {
        if (file.length() != length) return "length ${file.length()} instead of $length"
        RandomAccessFile(file, "r").use { input ->
            val buffer = ByteArray(64 * 1024)
            var position = 0L
            while (position < length) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), length - position).toInt())
                if (n <= 0) return "ends at $position"
                for (i in 0 until n) if (buffer[i] != byteAt(position + i)) return "byte ${position + i} differs"
                position += n
            }
        }
        return null
    }
}

internal class FileContent(private val file: File) : SimContent {
    override val length: Long = file.length()

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= length) return -1
        RandomAccessFile(file, "r").use { input ->
            input.seek(position)
            return input.read(buffer, offset, minOf(count.toLong(), length - position).toInt())
        }
    }
}

internal class SimRequest(val method: String, val path: String, val range: String?, val headers: Map<String, String>, val index: Int)

/** One URL of the server and how it misbehaves. Every field can be changed between requests of a running test. */
internal class SimRoute(val content: SimContent) {
    @Volatile var honourRange = true
    @Volatile var etag: String? = "\"v1\""
    @Volatile var bytesPerSecond = 0L

    /** Per request index (0 first): cut the connection after this many body bytes; null or absent = serve the whole body. */
    @Volatile var dropAfter: List<Long?> = emptyList()

    /** Per request index: answer with this status instead of the file (0 or absent = normal). */
    @Volatile var statusPlan: List<Int> = emptyList()

    /** Added to the Content-Length the server announces; the body stays what it is. */
    @Volatile var lengthDelta = 0L
    @Volatile var redirectTo: String? = null
    @Volatile var requiredCookie: String? = null
    @Volatile var requiredHeader: Pair<String, String>? = null
    @Volatile var contentType = "video/x-matroska"

    /** A plain GET (no Range) is answered without Content-Length and Accept-Ranges, as hosts behind a redirect page do; a Range request still gets its 206. */
    @Volatile var hideLengthOnPlainGet = false

    /** From this request index on, a request that carries Range gets [rangeFailStatus] (a host that refuses parallel ranges); -1 = never. */
    @Volatile var rangeFailFromIndex = -1
    @Volatile var rangeFailStatus = 429
    /** Host behaviours of issue 23. Concurrent requests above this get [refuseStatus] (0 = no cap); a request the client cut off still counts for [lingerMs]. */
    @Volatile var maxConcurrent = 0
    @Volatile var refuseStatus = 403
    @Volatile var lingerMs = 0L
    /** A GET on this path answers 302 to [tokenRedirectTo] with a fresh signed token; the target route must have [tokenTtlMs] > 0. */
    @Volatile var tokenRedirectTo: String? = null
    @Volatile var tokenTtlMs = 0L
    /** A response without Range hands out this cookie; a request with Range is refused (403) unless it sends it. */
    @Volatile var sessionCookie: String? = null
    @Volatile var requiredUserAgentPrefix: String? = null
    @Volatile var rejectHead = false
    /** Issue 22: a link that dies. Requests starting in [forbidFrom, forbidUntil) get [forbidStatus]; a body running into forbidFrom is cut there. -1 = off. */
    @Volatile var forbidFrom = -1L
    @Volatile var forbidUntil = Long.MAX_VALUE
    @Volatile var forbidStatus = 403
    val bytesServed = java.util.concurrent.atomic.AtomicLong()
    val inFlight = AtomicInteger()
    /** The most requests that were in flight at once. */
    val peakInFlight = AtomicInteger()
    val log = CopyOnWriteArrayList<SimRequest>()
    private val counter = AtomicInteger()
    fun nextIndex(): Int = counter.getAndIncrement()
}

/**
 * A small HTTP/1.1 server on a raw socket, so it can do what real hosts do wrong: ignore Range, throttle, cut the body,
 * announce a wrong length, answer 403/404/429/503, redirect, and want a cookie or header. One connection per request.
 */
internal class SimServer(private val host: String = "127.0.0.1") : AutoCloseable {
    private val socket = ServerSocket(0, 64, InetAddress.getByName(host))
    private val routes = ConcurrentHashMap<String, SimRoute>()
    private val tokens = ConcurrentHashMap<String, Long>()
    private val tokenCounter = AtomicInteger()
    val port: Int get() = socket.localPort

    fun url(path: String): String = "http://$host:$port$path"

    fun route(path: String, content: SimContent, configure: SimRoute.() -> Unit = {}): SimRoute =
        SimRoute(content).also { it.configure(); routes[path] = it }

    init {
        thread(isDaemon = true, name = "sim-http") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    return@thread
                }
                thread(isDaemon = true, name = "sim-http-conn") {
                    client.use {
                        try {
                            handle(it)
                        } catch (_: IOException) {
                            // The client closed first (a cancelled download); nothing to answer.
                        }
                    }
                }
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private fun head(out: OutputStream, status: Int, reason: String, headers: List<Pair<String, String>>) {
        val text = StringBuilder("HTTP/1.1 $status $reason\r\n")
        headers.forEach { (k, v) -> text.append(k).append(": ").append(v).append("\r\n") }
        text.append("Connection: close\r\n\r\n")
        out.write(text.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun plain(out: OutputStream, status: Int, reason: String, extra: List<Pair<String, String>> = emptyList()) {
        head(out, status, reason, listOf("Content-Type" to "text/plain", "Content-Length" to "5") + extra)
        out.write("error".toByteArray())
        out.flush()
    }

    private fun handle(client: Socket) {
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = input.readLine() ?: return
        val words = requestLine.split(' ')
        val method = words[0]
        val target = words.getOrElse(1) { "/" }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val headers = HashMap<String, String>()
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val out = BufferedOutputStream(client.getOutputStream(), 32 * 1024)
        val route = routes[path]
        if (route == null) {
            plain(out, 404, "Not Found")
            return
        }
        val index = route.nextIndex()
        route.log += SimRequest(method, path, headers["range"], headers, index)
        if (method == "HEAD" && route.rejectHead) {
            plain(out, 403, "HEAD refused")
            return
        }
        if (route.maxConcurrent > 0 && route.inFlight.get() >= route.maxConcurrent) {
            plain(out, route.refuseStatus, "Too many connections")
            return
        }
        route.peakInFlight.accumulateAndGet(route.inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
        var aborted = false
        try {
            serve(client, out, route, method, path, query, headers, index)
        } catch (e: IOException) {
            aborted = true
            throw e
        } finally {
            if (aborted && route.lingerMs > 0L) {
                thread(isDaemon = true) { Thread.sleep(route.lingerMs); route.inFlight.decrementAndGet() }
            } else route.inFlight.decrementAndGet()
        }
    }

    private fun serve(client: Socket, out: OutputStream, route: SimRoute, method: String, path: String, query: String, headers: Map<String, String>, index: Int) {
        route.requiredUserAgentPrefix?.let { prefix ->
            if (headers["user-agent"]?.startsWith(prefix) != true) return plain(out, 403, "Forbidden")
        }
        if (route.tokenTtlMs > 0L) {
            val token = query.substringAfter("tok=", "").substringBefore('&')
            val issued = tokens[token]
            if (issued == null || System.currentTimeMillis() - issued > route.tokenTtlMs) return plain(out, 403, "Token expired")
        }
        route.tokenRedirectTo?.let { target ->
            val token = "t" + tokenCounter.incrementAndGet()
            tokens[token] = System.currentTimeMillis()
            return head(out, 302, "Found", listOf("Location" to "http://127.0.0.1:$port$target?tok=$token", "Content-Length" to "0"))
        }
        route.sessionCookie?.let { cookie ->
            if (headers["range"] != null && headers["cookie"]?.contains(cookie) != true) return plain(out, 403, "Session required")
        }

        val planned = route.statusPlan.getOrNull(index) ?: 0
        if (planned != 0) {
            plain(out, planned, "Planned")
            return
        }
        val cookie = route.requiredCookie
        if (cookie != null && headers["cookie"]?.contains(cookie) != true) {
            plain(out, 403, "Forbidden")
            return
        }
        val required = route.requiredHeader
        if (required != null && headers[required.first.lowercase()] != required.second) {
            plain(out, 403, "Forbidden")
            return
        }
        route.redirectTo?.let { target ->
            head(out, 302, "Found", listOf("Location" to target, "Content-Length" to "0"))
            return
        }

        if (route.rangeFailFromIndex in 0..index && headers["range"] != null) {
            plain(out, route.rangeFailStatus, "Range refused")
            return
        }
        val length = route.content.length
        var start = 0L
        var end = length - 1
        var partial = false
        val range = headers["range"]
        if (route.honourRange && range != null) {
            val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range.trim())
            if (match != null) {
                start = match.groupValues[1].toLong()
                end = match.groupValues[2].toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)
                if (start >= length) {
                    head(out, 416, "Range Not Satisfiable", listOf("Content-Range" to "bytes */$length", "Content-Length" to "0"))
                    return
                }
                partial = true
            }
        }
        val fb = route.forbidFrom
        if (fb >= 0 && start >= fb && start < route.forbidUntil) return plain(out, route.forbidStatus, "Link expired")
        val stopAt = if (fb >= 0 && start < fb && end >= fb) fb else Long.MAX_VALUE
        val bodyLength = end - start + 1
        val common = ArrayList<Pair<String, String>>()
        common += "Content-Type" to route.contentType
        val hideLength = route.hideLengthOnPlainGet && !partial
        if (!hideLength) common += "Content-Length" to (bodyLength + route.lengthDelta).toString()
        if (route.honourRange && !hideLength) common += "Accept-Ranges" to "bytes"
        route.etag?.let { common += "ETag" to it }
        if (!partial) route.sessionCookie?.let { common += "Set-Cookie" to "$it; Path=/" }
        if (partial) {
            common += "Content-Range" to "bytes $start-$end/$length"
            head(out, 206, "Partial Content", common)
        } else {
            head(out, 200, "OK", common)
        }
        if (method == "HEAD") return

        val cut = route.dropAfter.getOrNull(index)
        val buffer = ByteArray(16 * 1024)
        var position = start
        var sent = 0L
        while (position <= end && position < stopAt) {
            var want = minOf(buffer.size.toLong(), end - position + 1).toInt()
            if (cut != null) want = minOf(want.toLong(), cut - sent).toInt()
            if (want <= 0) break
            val n = route.content.read(position, buffer, 0, want)
            if (n <= 0) break
            out.write(buffer, 0, n)
            out.flush()
            route.bytesServed.addAndGet(n.toLong())
            position += n
            sent += n
            val bps = route.bytesPerSecond
            if (bps > 0L) Thread.sleep(maxOf(1L, n * 1000L / bps))
        }
        // Leaving here closes the socket: after a cut that is a body shorter than Content-Length.
    }
}

// ---- client helpers --------------------------------------------------------------------------------------------------

internal class HttpReply(val status: Int, val body: ByteArray, val headers: Map<String?, List<String>>) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

internal fun httpGet(url: String, range: String? = null, timeoutMs: Int = 60_000): HttpReply {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = false
        if (range != null) connection.setRequestProperty("Range", range)
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val body = stream?.use { it.readBytes() } ?: ByteArray(0)
        return HttpReply(status, body, connection.headerFields)
    } finally {
        connection.disconnect()
    }
}

/** Fails with the first differing offset instead of a 6 MB array dump. */
internal fun assertBytesEqual(label: String, expected: ByteArray, actual: ByteArray) {
    if (expected.size != actual.size) throw AssertionError("$label: ${actual.size} bytes instead of ${expected.size}")
    for (i in expected.indices) {
        if (expected[i] != actual[i]) throw AssertionError("$label: byte $i is ${actual[i]} instead of ${expected[i]}")
    }
}

internal fun assertFilesEqual(label: String, expected: File, actual: File) {
    if (!actual.isFile) throw AssertionError("$label: ${actual.name} does not exist")
    if (expected.length() != actual.length()) throw AssertionError("$label: ${actual.length()} bytes instead of ${expected.length()}")
    RandomAccessFile(expected, "r").use { a ->
        RandomAccessFile(actual, "r").use { b ->
            val x = ByteArray(256 * 1024)
            val y = ByteArray(256 * 1024)
            var position = 0L
            while (position < expected.length()) {
                val n = minOf(x.size.toLong(), expected.length() - position).toInt()
                a.readFully(x, 0, n)
                b.readFully(y, 0, n)
                for (i in 0 until n) if (x[i] != y[i]) throw AssertionError("$label: byte ${position + i} differs")
                position += n
            }
        }
    }
}

/** Polls [condition] every 20 ms until it holds or [timeoutMs] passes; true when it held. */
internal fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        Thread.sleep(20)
    }
    return condition()
}

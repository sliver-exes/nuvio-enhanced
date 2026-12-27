package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.GrowingConnection
import com.nuvio.app.features.downloads.HttpRange
import com.nuvio.app.features.downloads.LOOPBACK_PATH_PREFIX
import com.nuvio.app.features.downloads.LoopbackListener
import com.nuvio.app.features.downloads.parseHttpRange
import com.nuvio.app.features.downloads.parseHttpRequestHead
import com.nuvio.app.features.downloads.startLoopbackListener
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.random.Random

/** Content type for the saved video's extension, so the player picks the right demuxer. */
internal fun videoMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "mp4", "m4v" -> "video/mp4"
    "mov" -> "video/quicktime"
    "avi" -> "video/x-msvideo"
    "ts", "m2ts", "mts" -> "video/mp2t"
    "flv" -> "video/x-flv"
    "mpg", "mpeg" -> "video/mpeg"
    "ogv" -> "video/ogg"
    "wmv" -> "video/x-ms-wmv"
    else -> "application/octet-stream"
}

/**
 * Answers HTTP requests for a [VirtualFile]. Every connection gets its own reader from [openSource] (one
 * [VirtualFileSource], so each reader keeps its own HTTP connections and file handles), and the player's
 * parallel and seeking reads do not disturb each other.
 */
internal class ArchiveRangeResponder(
    private val file: VirtualFile,
    private val path: String,
    private val openSource: () -> ArchiveByteSource?,
    private val isClosed: () -> Boolean = { false },
) {
    fun respond(connection: GrowingConnection) {
        val head = connection.readHead()?.let(::parseHttpRequestHead) ?: return
        val total = file.size
        if (head.path != path || total <= 0L) return sendStatus(connection, "404 Not Found")
        if (head.method != "GET" && head.method != "HEAD") return sendStatus(connection, "405 Method Not Allowed")
        val range = parseHttpRange(head.header("range"), total)
        val (start, end) = when (range) {
            HttpRange.Whole -> 0L to total - 1
            is HttpRange.Part -> range.start to range.endInclusive
            HttpRange.Unsatisfiable ->
                return sendStatus(connection, "416 Range Not Satisfiable", "Content-Range: bytes */$total\r\n")
        }
        val partial = range is HttpRange.Part
        val extra = if (partial) "Content-Range: bytes $start-$end/$total\r\n" else ""
        sendHead(connection, if (partial) "206 Partial Content" else "200 OK", end - start + 1, extra)
        if (head.method == "HEAD") return
        val source = openSource() ?: return
        try {
            val buffer = ByteArray(CHUNK_BYTES)
            var position = start
            while (position <= end && !isClosed()) {
                val want = minOf(buffer.size.toLong(), end - position + 1).toInt()
                val read = source.readAt(position, buffer, 0, want)
                if (read <= 0) return
                connection.write(buffer, 0, read)
                position += read
            }
        } finally {
            source.close()
        }
    }

    private fun sendStatus(connection: GrowingConnection, status: String, extra: String = "") =
        sendHead(connection, status, 0L, extra)

    private fun sendHead(connection: GrowingConnection, status: String, length: Long, extra: String) {
        val text = "HTTP/1.1 $status\r\nContent-Type: ${file.mime}\r\nAccept-Ranges: bytes\r\n" +
            "Content-Length: $length\r\n$extra" + "Connection: close\r\n\r\n"
        val bytes = text.encodeToByteArray()
        connection.write(bytes, 0, bytes.size)
    }

    companion object {
        const val CHUNK_BYTES = 64 * 1024
    }
}

/** A running loopback server for one archive video. */
internal class ArchiveRangeServer private constructor(
    private val listener: LoopbackListener,
    val url: String,
    private val onClose: () -> Unit = {},
) {
    @kotlin.concurrent.Volatile
    var closed = false
        private set

    fun close() {
        closed = true
        listener.close()
        runCatching(onClose)
    }

    companion object {
        /**
         * Starts a server for the video described by [mapping]. The path uses the growing-file prefix so the
         * iOS player bridge raises libmpv's network timeout (it keys on that segment).
         */
        fun start(
            file: VirtualFile,
            opener: SegmentOpener = PlatformSegmentOpener,
            onClose: () -> Unit = {},
        ): ArchiveRangeServer? {
            val safeName = file.name.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
                .joinToString("").ifEmpty { "video" }
            val token = Random.nextBytes(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val path = "/$LOOPBACK_PATH_PREFIX/$token/$safeName"
            var server: ArchiveRangeServer? = null
            val responder = ArchiveRangeResponder(file, path, { VirtualFileSource(file, opener) }, isClosed = { server?.closed == true })
            val listener = startLoopbackListener { connection ->
                try {
                    responder.respond(connection)
                } catch (_: Throwable) {
                    // The player closed its end; the connection ends either way.
                } finally {
                    connection.close()
                }
            } ?: return null
            return ArchiveRangeServer(listener, "http://127.0.0.1:${listener.port}$path", onClose).also { server = it }
        }
    }
}

/** Servers running for players, by the URL the player was given; closed when the player is. */
internal object ArchiveServers {
    private val lock = SynchronizedObject()
    private val servers = HashMap<String, ArchiveRangeServer>()

    /** Starts a server and returns the URL to hand to the player; null when no loopback port could be opened. */
    fun serve(file: VirtualFile, opener: SegmentOpener = PlatformSegmentOpener, onClose: () -> Unit = {}): String? {
        val server = ArchiveRangeServer.start(file, opener, onClose) ?: return null
        synchronized(lock) { servers[server.url] = server }
        return server.url
    }

    /** Stops the server that handed out [url]. Safe for any URL. */
    fun release(url: String) {
        val server = synchronized(lock) { servers.remove(url) }
        server?.close()
    }
}

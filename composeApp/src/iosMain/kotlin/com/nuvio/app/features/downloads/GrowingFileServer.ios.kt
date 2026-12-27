@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.downloads

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import platform.posix.AF_INET
import platform.posix.FILE
import platform.posix.POLLIN
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_REUSEADDR
import platform.posix.accept
import platform.posix.bind
import platform.posix.close as posixClose
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.usleep

private const val MAX_HEAD_BYTES = 16 * 1024
private const val HEAD_READ_TIMEOUT_MS = 10_000
private const val ACCEPT_POLL_MS = 500

/** 127.0.0.1 in network byte order, read as a little-endian UInt (every iOS device is little-endian). */
private const val LOOPBACK_NETWORK_ORDER: UInt = 0x0100007Fu

private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal actual fun growingServerSleep(ms: Long) {
    usleep((ms * 1000L).convert())
}

internal actual fun startLoopbackListener(onConnection: (GrowingConnection) -> Unit): LoopbackListener? {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    if (fd < 0) return null
    val port = memScoped {
        val one = alloc<IntVar>().apply { value = 1 }
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
        val address = alloc<sockaddr_in>()
        memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
        address.sin_len = sizeOf<sockaddr_in>().convert()
        address.sin_family = AF_INET.convert()
        address.sin_port = 0u
        address.sin_addr.s_addr = LOOPBACK_NETWORK_ORDER
        if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) return@memScoped -1
        if (listen(fd, 16) != 0) return@memScoped -1
        val length = alloc<UIntVar>().apply { value = sizeOf<sockaddr_in>().convert() }
        if (getsockname(fd, address.ptr.reinterpret(), length.ptr) != 0) return@memScoped -1
        val network = address.sin_port.toInt()
        ((network and 0xff) shl 8) or ((network shr 8) and 0xff)
    }
    if (port <= 0) {
        posixClose(fd)
        return null
    }
    val listener = PosixListener(fd, port)
    serverScope.launch {
        // poll() with a timeout, so closing the listener ends the loop without relying on accept() waking up.
        while (!listener.closed) {
            if (!waitReadable(fd, ACCEPT_POLL_MS)) continue
            val client = accept(fd, null, null)
            if (client < 0) continue
            memScoped {
                val one = alloc<IntVar>().apply { value = 1 }
                // A write to a closed peer must be an error, not a SIGPIPE that ends the app.
                setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, one.ptr, sizeOf<IntVar>().convert())
            }
            launch { onConnection(PosixConnection(client)) }
        }
        posixClose(fd)
    }
    return listener
}

private class PosixListener(val fd: Int, override val port: Int) : LoopbackListener {
    @Volatile
    var closed = false

    override fun close() {
        closed = true
    }
}

/** True when [fd] is readable within [timeoutMs]. */
private fun waitReadable(fd: Int, timeoutMs: Int): Boolean = memScoped {
    val entry = alloc<pollfd>()
    entry.fd = fd
    entry.events = POLLIN.convert()
    entry.revents = 0
    poll(entry.ptr, 1.convert(), timeoutMs) > 0
}

private class PosixConnection(private val fd: Int) : GrowingConnection {
    override fun readHead(): String? {
        val head = StringBuilder()
        val byte = ByteArray(1)
        var matched = 0
        while (matched < 4 && head.length < MAX_HEAD_BYTES) {
            if (!waitReadable(fd, HEAD_READ_TIMEOUT_MS)) return null
            val read = byte.usePinned { recv(fd, it.addressOf(0), 1.convert(), 0) }
            if (read <= 0L) return null
            val value = byte[0].toInt() and 0xff
            head.append(value.toChar())
            matched = if (value == "\r\n\r\n"[matched].code) matched + 1 else if (value == '\r'.code) 1 else 0
        }
        return if (matched == 4) head.toString() else null
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        var sent = 0
        buffer.usePinned { pinned ->
            while (sent < length) {
                val written = send(fd, pinned.addressOf(offset + sent), (length - sent).convert(), 0)
                if (written <= 0L) throw IllegalStateException("Connection closed")
                sent += written.toInt()
            }
        }
    }

    override fun close() {
        shutdown(fd, SHUT_RDWR)
        posixClose(fd)
    }
}

/** Reads a download's .part file, or the finished file once the .part has been renamed to it. */
internal class FileGrowingReader(private val partPath: String, private val finalPath: String) : GrowingFileReader {
    // Opened on the first read: a download moved out of the background session creates its .part late.
    private var file: CPointer<FILE>? = null

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
        val handle = file
            // A folder picked in Files can be opened only inside its security scope; the descriptor stays valid after it.
            ?: withDownloadsDirectory { platform.posix.fopen(partPath, "rb") ?: platform.posix.fopen(finalPath, "rb") }?.also { file = it }
            ?: return -1
        if (platform.posix.fseeko(handle, offset, platform.posix.SEEK_SET) != 0) return -1
        val read = buffer.usePinned { platform.posix.fread(it.addressOf(bufferOffset), 1.convert(), length.convert(), handle) }
        return if (read.toLong() > 0L) read.toInt() else -1
    }

    override fun close() {
        file?.let { platform.posix.fclose(it) }
    }
}

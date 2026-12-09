package com.nuvio.app.features.downloads

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

private const val MAX_HEAD_BYTES = 16 * 1024
private const val HEAD_READ_TIMEOUT_MS = 10_000

internal actual fun growingServerSleep(ms: Long) {
    Thread.sleep(ms)
}

internal actual fun startLoopbackListener(onConnection: (GrowingConnection) -> Unit): LoopbackListener? {
    val server = try {
        ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    } catch (_: IOException) {
        return null
    }
    val acceptor = Thread {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            Thread { onConnection(SocketConnection(socket)) }.apply { name = "growing-file-conn"; isDaemon = true }.start()
        }
    }.apply { name = "growing-file-accept"; isDaemon = true }
    acceptor.start()
    return object : LoopbackListener {
        override val port: Int get() = server.localPort

        override fun close() {
            runCatching { server.close() }
        }
    }
}

private class SocketConnection(private val socket: Socket) : GrowingConnection {
    override fun readHead(): String? = try {
        socket.soTimeout = HEAD_READ_TIMEOUT_MS
        val input = socket.getInputStream()
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4 && head.size() < MAX_HEAD_BYTES) {
            val byte = input.read()
            if (byte < 0) return null
            head.write(byte)
            matched = if (byte == "\r\n\r\n"[matched].code) matched + 1 else if (byte == '\r'.code) 1 else 0
        }
        socket.soTimeout = 0
        if (matched == 4) head.toString(Charsets.ISO_8859_1.name()) else null
    } catch (_: IOException) {
        null
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        socket.getOutputStream().write(buffer, offset, length)
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

/** Reads a download's .part file, or the finished file once the .part has been renamed to it. */
internal class FileGrowingReader(partPath: String, finalPath: String) : GrowingFileReader {
    private val raf: RandomAccessFile? = runCatching {
        RandomAccessFile(File(partPath).takeIf { it.isFile } ?: File(finalPath), "r")
    }.getOrNull()

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
        val handle = raf ?: return -1
        handle.seek(offset)
        return handle.read(buffer, bufferOffset, length)
    }

    override fun close() {
        runCatching { raf?.close() }
    }
}

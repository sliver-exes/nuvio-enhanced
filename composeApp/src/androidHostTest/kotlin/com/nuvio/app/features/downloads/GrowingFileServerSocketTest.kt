package com.nuvio.app.features.downloads

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GrowingFileServerSocketTest {
    private fun pattern(index: Int) = ((index % 250) + 1).toByte() // never zero

    @Test
    fun aSparseFileNeverLeaksItsZeroHolesAndTheStreamWaitsForTheRest() {
        val directory = File.createTempFile("growing", "dir").apply { delete(); mkdirs() }
        try {
            val part = File(directory, "t.mkv.part")
            val total = 200_000
            val safeEnd = 120_000
            // Segments write ahead of the contiguous prefix: bytes 150_000.. are on disk, 120_000..149_999 are a hole.
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(total.toLong())
                raf.seek(0)
                raf.write(ByteArray(safeEnd) { pattern(it) })
                raf.seek(150_000)
                raf.write(ByteArray(total - 150_000) { pattern(150_000 + it) })
            }
            val safe = AtomicLong(safeEnd.toLong())
            val growing = GrowingLocalFile(
                partPath = part.absolutePath,
                finalPath = File(directory, "t.mkv").absolutePath,
                totalBytes = total.toLong(),
                safeBytes = { safe.get() },
                openReader = { FileGrowingReader(part.absolutePath, File(directory, "t.mkv").absolutePath) },
                isRunning = { true },
            )
            val server = GrowingFileServer.start(growing, "t.mkv") ?: error("server did not start")
            try {
                val uri = java.net.URI(server.url)
                Socket(uri.host, uri.port).use { socket ->
                    socket.soTimeout = 15_000
                    socket.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\nHost: x\r\nRange: bytes=0-\r\n\r\n".toByteArray())
                    socket.getOutputStream().flush()
                    // Release the rest of the file only after the reader had to wait at the safe prefix.
                    Thread {
                        Thread.sleep(600)
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.seek(safeEnd.toLong())
                            raf.write(ByteArray(150_000 - safeEnd) { pattern(safeEnd + it) })
                        }
                        safe.set(total.toLong())
                    }.start()
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    val input = socket.getInputStream()
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        bytes.write(buffer, 0, read)
                    }
                    val response = bytes.toByteArray()
                    val split = String(response, Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
                    val head = String(response, 0, split, Charsets.ISO_8859_1)
                    assertTrue(head.startsWith("HTTP/1.1 206") || head.startsWith("HTTP/1.1 200"), head)
                    val body = response.copyOfRange(split, response.size)
                    assertEquals(total, body.size)
                    assertTrue(body.indices.all { body[it] == pattern(it) }, "a zero hole was served")
                }
            } finally {
                server.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}

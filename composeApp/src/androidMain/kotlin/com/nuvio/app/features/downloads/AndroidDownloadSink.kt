package com.nuvio.app.features.downloads

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

internal interface DownloadSink {
    fun length(): Long

    fun open(append: Boolean): FileOutputStream

    /** A channel positioned at [offset] that keeps the bytes before it, for parallel segment writes. */
    fun openAt(offset: Long): FileChannel

    /** Reads [length] bytes at [offset]; fails when the file is shorter than that. */
    fun readAt(offset: Long, length: Int): ByteArray

    /** Cuts the file to [size] bytes; a no-op when it is already that short. */
    fun truncate(size: Long) {
        if (length() > size) openAt(size).use { it.truncate(size) }
    }
}

internal class FileDownloadSink(private val file: File) : DownloadSink {
    override fun length(): Long = file.takeIf(File::isFile)?.length() ?: 0L

    override fun open(append: Boolean): FileOutputStream {
        val parent = file.parentFile
        check(parent == null || parent.isDirectory || parent.mkdirs()) { "Cannot create downloads directory" }
        return FileOutputStream(file, append)
    }

    override fun readAt(offset: Long, length: Int): ByteArray = RandomAccessFile(file, "r").use { input ->
        ByteArray(length).also { input.seek(offset); input.readFully(it) }
    }

    override fun openAt(offset: Long): FileChannel {
        val parent = file.parentFile
        check(parent == null || parent.isDirectory || parent.mkdirs()) { "Cannot create downloads directory" }
        return RandomAccessFile(file, "rw").channel.also { it.position(offset) }
    }
}

internal class DocumentDownloadSink(
    private val context: Context,
    private val uri: Uri,
) : DownloadSink {
    override fun length(): Long = try {
        openDescriptor("r").use { it.statSize.coerceAtLeast(0L) }
    } catch (_: FileNotFoundException) {
        0L
    }

    override fun open(append: Boolean): FileOutputStream {
        val pfd = openDescriptor("rw")
        val output = DescriptorOutputStream(pfd)
        try {
            val channel = output.channel
            if (append) channel.position(pfd.statSize.coerceAtLeast(0L)) else channel.truncate(0L)
        } catch (error: Throwable) {
            output.close()
            throw error
        }
        return output
    }

    override fun readAt(offset: Long, length: Int): ByteArray = openDescriptor("r").use { pfd ->
        java.io.FileInputStream(pfd.fileDescriptor).use { input ->
            input.channel.position(offset)
            ByteArray(length).also { java.io.DataInputStream(input).readFully(it) }
        }
    }

    override fun openAt(offset: Long): FileChannel {
        val output = ParcelFileDescriptor.AutoCloseOutputStream(openDescriptor("rw"))
        try {
            return output.channel.also { it.position(offset) }
        } catch (error: Throwable) {
            output.close()
            throw error
        }
    }

    private fun openDescriptor(mode: String): ParcelFileDescriptor = try {
        context.contentResolver.openFileDescriptor(uri, mode)
            ?: throw IOException("Could not open the file in the selected download location")
    } catch (denied: SecurityException) {
        throw IOException("Access to the selected download location was revoked", denied)
    }

    private class DescriptorOutputStream(
        private val pfd: ParcelFileDescriptor,
    ) : FileOutputStream(pfd.fileDescriptor) {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            try {
                super.close()
            } finally {
                pfd.close()
            }
        }
    }
}

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nuvio.app.features.downloads.GrowingLocalFile
import com.nuvio.app.features.downloads.GrowingLocalFiles
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Reads a download's .part file while the download still writes it. It never reads past the
 * download's contiguous safe prefix (parallel segments leave zero holes beyond it, so the file
 * length is not the prefix); there it waits for more bytes instead of ending, and ends only once
 * the download is no longer running. The
 * finished file is read once the .part has been renamed to it, so a reopen after the rename works.
 */
internal class GrowingFileDataSource(private val file: GrowingLocalFile) : BaseDataSource(false) {
    private var raf: RandomAccessFile? = null
    private var openedUri: Uri? = null
    private var bytesRemaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        openedUri = dataSpec.uri
        transferInitializing(dataSpec)
        val part = File(file.partPath)
        val source = if (part.isFile) part else File(file.finalPath).takeIf { it.isFile }
            ?: throw FileNotFoundException(file.finalPath)
        val handle = RandomAccessFile(source, "r")
        try {
            handle.seek(dataSpec.position)
        } catch (error: IOException) {
            handle.close()
            throw error
        }
        raf = handle
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            // The total is known up front; the bytes not on disk yet arrive while the download runs.
            file.totalBytes != null -> (file.totalBytes - dataSpec.position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val handle = raf ?: throw IOException("Not open")
        while (true) {
            // Read the flag first: bytes written between the read and the check are picked up by the next read.
            val running = file.isRunning() && File(file.partPath).isFile
            val position = handle.filePointer
            val available = file.safeBytes() - position
            var toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(bytesRemaining, length.toLong()).toInt()
            toRead = minOf(toRead.toLong(), available.coerceAtLeast(0L)).toInt()
            val read = if (toRead > 0) handle.read(buffer, offset, toRead) else 0
            if (read > 0) {
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
                bytesTransferred(read)
                return read
            }
            if (!running) {
                // A declared length that the file never reaches is a download that stopped early.
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) throw EOFException()
                return C.RESULT_END_OF_INPUT
            }
            try {
                Thread.sleep(POLL_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
        }
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        try {
            raf?.close()
        } finally {
            raf = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private companion object {
        const val POLL_MS = 150L
    }
}

/** Routes a growing download's URL to [GrowingFileDataSource]; every other URL goes to [upstream]. */
private class GrowingAwareDataSource(private val upstream: DataSource) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource = upstream

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val growing = GrowingLocalFiles.forUrl(dataSpec.uri.toString())
        active = if (growing != null) {
            GrowingFileDataSource(growing).also { source -> listeners.forEach(source::addTransferListener) }
        } else {
            upstream
        }
        return active.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)

    override fun getUri(): Uri? = active.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders

    override fun close() {
        try {
            active.close()
        } finally {
            active = upstream
        }
    }
}

internal fun DataSource.Factory.withGrowingLocalFiles(): DataSource.Factory {
    val base = this
    return DataSource.Factory { GrowingAwareDataSource(base.createDataSource()) }
}

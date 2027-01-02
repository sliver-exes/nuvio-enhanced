package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nuvio.app.features.downloads.GrowingFileReader
import com.nuvio.app.features.downloads.GrowingLocalFile
import com.nuvio.app.features.downloads.GrowingReadWatch
import com.nuvio.app.features.downloads.GrowingRemoteReads
import com.nuvio.app.features.downloads.GrowingLocalFiles
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Reads a download's .part file while the download still writes it. It never reads past the
 * download's contiguous safe prefix (parallel segments leave zero holes beyond it, so the file
 * length is not the prefix); there it waits for more bytes instead of ending, and ends only once
 * the download has stayed stopped for [STOPPED_GRACE_MS] (a paused download makes the player
 * buffer, not stop). The finished file is read once the .part has been renamed to it, so a reopen after the rename works.
 */
internal class GrowingFileDataSource(private val file: GrowingLocalFile) : BaseDataSource(false) {
    private var reader: GrowingFileReader? = null
    private var openedUri: Uri? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var opened = false
    private var watch: GrowingReadWatch? = null
    private var remote: GrowingRemoteReads? = null // fork:dl:partial-remote

    override fun open(dataSpec: DataSpec): Long {
        openedUri = dataSpec.uri
        transferInitializing(dataSpec)
        reader = file.openReaderOrSourceOnly() ?: throw FileNotFoundException(file.finalPath) // fork:hotfix451
        position = dataSpec.position
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            // The total is known up front; the bytes not on disk yet arrive while the download runs.
            file.totalBytes != null -> (file.totalBytes - dataSpec.position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        watch = file.opened(position)
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val source = reader ?: throw IOException("Not open")
        var stoppedMs = 0L
        while (true) {
            // Read the flag first: bytes written between the read and the check are picked up by the next read.
            val running = file.isRunning()
            val available = file.readableAt(position) // fork:dl:partial-remote
            var toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(bytesRemaining, length.toLong()).toInt()
            toRead = minOf(toRead.toLong(), available.coerceAtLeast(0L)).toInt()
            var read = if (toRead > 0) source.readAt(position, buffer, offset, toRead) else 0
            if (read <= 0) {
                // fork:dl:partial-remote: not on disk (a seek past the downloaded part): read it from the source.
                val wanted = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(bytesRemaining, length.toLong()).toInt()
                read = (remote ?: GrowingRemoteReads(file).also { remote = it }).read(position, running, buffer, offset, wanted)
            }
            if (read > 0) {
                position += read
                file.readTo(position)
                watch?.firstByte("ExoPlayer")
                watch = null
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
                bytesTransferred(read)
                return read
            }
            if (!running && file.readableAt(position) <= 0L && stoppedMs >= STOPPED_GRACE_MS) {
                // A declared length that the file never reaches is a download that stopped early.
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) throw EOFException()
                return C.RESULT_END_OF_INPUT
            }
            try {
                Thread.sleep(POLL_MS)
                if (!running) stoppedMs += POLL_MS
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
            remote?.close() // fork:dl:partial-remote
            remote = null
            reader?.close()
        } finally {
            reader = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private companion object {
        const val POLL_MS = 150L

        /** A download that stays stopped this long behind the player ends the stream with an error. */
        const val STOPPED_GRACE_MS = 10L * 60 * 1000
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

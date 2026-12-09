package com.nuvio.app.features.downloads

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A download written in place to a document in the user's chosen folder (`<name>.part`, renamed to
 * the final name when done). The document is read through its own read-only descriptor while the
 * transfer writes it; whether a provider allows that at the same time is up to the provider.
 */
internal class GrowingDocument(
    private val context: Context,
    private val fileName: String,
    private val store: AndroidDownloadStore?,
) {
    private var checkedAt = 0L
    private var cachedSafe = 0L

    /** The .part document while the transfer runs, the finished document once it was renamed. */
    fun currentUri(): Uri? {
        store?.get(fileName)?.partialDocumentUri?.takeIf(AndroidDownloadExport::exists)?.let { return Uri.parse(it) }
        return DownloadsRepository.uiState.value.items.firstOrNull { it.fileName == fileName }
            ?.localFileUri
            ?.takeIf { AndroidDownloadExport.isContentUri(it) && AndroidDownloadExport.exists(it) }
            ?.let(Uri::parse)
    }

    /** Document length, held back to the store's contiguous prefix while parallel segments run. */
    @Synchronized
    fun safeBytes(): Long {
        val now = SystemClock.elapsedRealtime()
        // A stale value is only ever smaller than the truth; the document is asked a few times a second.
        if (now - checkedAt < QUERY_INTERVAL_MS) return cachedSafe
        val uri = currentUri()
        cachedSafe = if (uri == null) 0L else {
            val length = runCatching { AndroidDownloadExport.sink(uri.toString()).length() }.getOrDefault(0L)
            val running = store?.get(fileName)?.takeIf { it.partialDocumentUri == uri.toString() }
            minOf(length, running?.safeOffset ?: Long.MAX_VALUE)
        }
        checkedAt = now
        return cachedSafe
    }

    fun openReader(): GrowingFileReader? {
        val uri = currentUri() ?: return null
        return try {
            DocumentGrowingReader(context.contentResolver.openFileDescriptor(uri, "r") ?: return null)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private companion object {
        const val QUERY_INTERVAL_MS = 250L
    }
}

private class DocumentGrowingReader(private val descriptor: ParcelFileDescriptor) : GrowingFileReader {
    private val input = FileInputStream(descriptor.fileDescriptor)
    private val channel: FileChannel = input.channel

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int =
        channel.read(ByteBuffer.wrap(buffer, bufferOffset, length), offset)

    override fun close() {
        runCatching { input.close() }
        runCatching { descriptor.close() }
    }
}

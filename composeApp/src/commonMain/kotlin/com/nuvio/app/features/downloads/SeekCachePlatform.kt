package com.nuvio.app.features.downloads

import io.ktor.client.HttpClient

/** The cache file of one playback. Writes come from the fetcher alone; every reader opens its own handle. */
internal interface SeekCacheFile {
    val path: String

    fun writeAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int)

    /** A positional reader on its own handle; null when the file cannot be opened. */
    fun openReader(): GrowingFileReader?

    /** Closes the write handle. */
    fun close()

    fun delete()

    /**
     * Renames the file to the `.part` of the download [fileName] (open handles keep working) and
     * reports whether it now is there. Only a file that holds the plain prefix of the source may be moved.
     */
    fun moveToDownloadPart(fileName: String): Boolean
}

internal expect object SeekCachePlatform {
    /** Free bytes on the volume of the cache; 0 when unknown. */
    fun freeBytes(): Long

    /** Creates an empty cache file named [name] and removes leftovers of earlier runs; null when it cannot. */
    fun create(name: String): SeekCacheFile?

    /** A client that follows redirects and has no total-time limit, for long streams. */
    fun httpClient(): HttpClient
}

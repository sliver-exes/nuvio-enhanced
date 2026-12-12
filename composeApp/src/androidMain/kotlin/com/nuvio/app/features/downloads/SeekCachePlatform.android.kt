package com.nuvio.app.features.downloads

import android.content.Context
import android.os.StatFs
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

private const val CACHE_PREFIX = "seekcache-"
private const val CACHE_SUFFIX = ".cache"

/** Seek cache files live next to the downloads' own `.part` files, so a download can take one over by renaming it. */
internal actual object SeekCachePlatform {
    private var appContext: Context? = null
    private val live = ConcurrentHashMap.newKeySet<String>()

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    private fun directory(): File? = appContext?.let { File(it.filesDir, "downloads") }

    actual fun freeBytes(): Long {
        val directory = directory() ?: return 0L
        return runCatching {
            directory.mkdirs()
            StatFs(directory.path).availableBytes.coerceAtLeast(0L)
        }.getOrDefault(0L)
    }

    actual fun create(name: String): SeekCacheFile? {
        val directory = directory() ?: return null
        if (!directory.isDirectory && !directory.mkdirs()) return null
        // A file left by a run that was killed is never read again.
        directory.listFiles { file -> file.name.startsWith(CACHE_PREFIX) && file.name.endsWith(CACHE_SUFFIX) && file.name !in live }
            ?.forEach(File::delete)
        val file = File(directory, "$name$CACHE_SUFFIX")
        return runCatching { FileSeekCache(file) }.getOrNull()?.also { live += file.name }
    }

    actual fun httpClient(): HttpClient = HttpClient(OkHttp) {
        followRedirects = false
        expectSuccess = false
        engine {
            // The downloader's client: HTTP/1.1, the app's DNS, redirects followed by OkHttp, a 60 s read timeout.
            preconfigured = downloadHttpClient
        }
    }

    internal fun forget(name: String) {
        live -= name
    }
}

private class FileSeekCache(private var file: File) : SeekCacheFile {
    private val writer = RandomAccessFile(file, "rw")

    override val path: String get() = file.absolutePath

    override fun writeAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int) {
        writer.seek(offset)
        writer.write(buffer, bufferOffset, length)
    }

    override fun openReader(): GrowingFileReader? = path.let { FileGrowingReader(it, it) }

    override fun close() {
        runCatching { writer.close() }
    }

    override fun delete() {
        SeekCachePlatform.forget(file.name)
        file.delete()
    }

    override fun moveToDownloadPart(fileName: String): Boolean {
        val target = File(file.parentFile, "$fileName.part")
        if (target.exists() || !file.renameTo(target)) return false
        SeekCachePlatform.forget(file.name)
        file = target
        return true
    }
}

package com.nuvio.app.features.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import android.util.LruCache
import com.nuvio.app.core.network.SharedOkHttpClient
import okhttp3.Request

internal object DownloadNotificationArtwork {
    private const val MAX_SIDE_PX = 256
    private val cache = LruCache<String, Bitmap>(8)

    fun url(item: DownloadItem): String? =
        listOf(item.episodeThumbnail, item.poster, item.background)
            .firstOrNull { it?.startsWith("http", ignoreCase = true) == true }

    /** Network is only touched off the main thread; on the main thread this is a cache lookup. */
    fun bitmap(item: DownloadItem): Bitmap? {
        val url = url(item) ?: return null
        cache.get(url)?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return fetch(url)?.also { cache.put(url, it) }
    }

    private fun fetch(url: String): Bitmap? = runCatching {
        SharedOkHttpClient.base.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val decoded = BitmapFactory.decodeStream(response.body?.byteStream()) ?: return null
            val scale = MAX_SIDE_PX.toFloat() / maxOf(decoded.width, decoded.height)
            if (scale >= 1f) decoded else Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        }
    }.getOrNull()
}

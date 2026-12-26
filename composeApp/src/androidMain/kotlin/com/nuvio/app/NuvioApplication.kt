package com.nuvio.app

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.nuvio.app.features.storage.StorageCache
import com.nuvio.app.core.logging.AppDiagnostics
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.logging.processMemorySummary
import com.nuvio.app.core.logging.trimLevelName
import com.nuvio.app.core.memory.PlaybackAliveStorage
import com.nuvio.app.core.memory.PlaybackDiagnostics
import com.nuvio.app.core.memory.PlatformMemoryProbe
import com.nuvio.app.core.network.NetworkHold
import com.nuvio.app.core.network.NetworkPowerSettings
import com.nuvio.app.core.network.DnsPlatform
import com.nuvio.app.core.network.SharedOkHttpClient
import com.nuvio.app.core.network.NetworkErrorInterceptor
import com.nuvio.app.core.poster.CustomPosterFallbackInterceptor
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.servers.plex.PlexArtworkInterceptor
import com.nuvio.app.features.servers.silo.SiloArtworkInterceptor
import io.ktor.client.HttpClient
import okio.Path.Companion.toOkioPath
import io.ktor.client.engine.okhttp.OkHttp

/**
 * Custom Application class that implements [SingletonImageLoader.Factory] to guarantee
 * the Coil ImageLoader (with [CustomPosterFallbackInterceptor]) is created before any
 * image request. Without this, Coil's auto-init ContentProvider creates the singleton
 * before MainActivity.onCreate, and interceptors registered later are ignored.
 */
class NuvioApplication : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        DnsPlatform.initialize(this)
        PlatformMemoryProbe.initialize(this)
        PlaybackAliveStorage.initialize(this)
        NetworkHold.initialize(this)
        NetworkPowerSettings.initialize(this)
        AppDiagnostics.install(this)
        PlaybackDiagnostics.extraSample = {
            listOfNotNull(processMemorySummary(), P2pStreamingEngine.memorySummary()).joinToString(" ")
        }
    }

    // Only the foreground levels are memory pressure on a playing app; UI_HIDDEN and above fire on
    // every trip to the background. The RUNNING_* constants are deprecated but still delivered before API 34.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        InAppLogger.info("Player/Memory", "onTrimMemory level=$level (${trimLevelName(level)})")
        if (level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN) {
            PlaybackDiagnostics.onMemoryWarning("onTrimMemory($level)")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        PlaybackDiagnostics.onMemoryWarning("onLowMemory")
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader {
        return ImageLoader.Builder(context)
            .crossfade(true)
            .diskCachePolicy(CachePolicy.ENABLED)
            // Coil's own disk cache unless the user set a limit in Account > Storage & cache (same folder either way).
            .apply {
                val capMb = StorageCache.loadCaps().artMb
                if (capMb != null) {
                    diskCache {
                        DiskCache.Builder()
                            .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                            .maxSizeBytes(capMb * 1024L * 1024L)
                            .build()
                    }
                }
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .components {
                add(CustomPosterFallbackInterceptor())
                add(PlexArtworkInterceptor())
                add(SiloArtworkInterceptor())
                add(SvgDecoder.Factory())
                add(
                    KtorNetworkFetcherFactory(
                        httpClient = {
                            HttpClient(OkHttp) {
                                engine {
                                    preconfigured = SharedOkHttpClient.base
                                    addInterceptor(NetworkErrorInterceptor())
                                }
                            }
                        },
                        cacheStrategy = { CacheControlCacheStrategy() },
                    ),
                )
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
    }
}

package com.nuvio.app.features.p2p

import android.content.Context
import android.os.StatFs
import com.nuvio.app.core.i18n.localizedP2pCacheReduced
import com.nuvio.app.core.i18n.localizedP2pStorageLow
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.ui.NuvioToastController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val BYTES_PER_MB = 1024L * 1024L

private val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * The cache size the free storage can carry. The budget is a ceiling the engine fills while it
 * streams, so a nearly full phone runs out of space for everything else (databases, preferences)
 * long before the engine stops. Shrinks the cache and says so, or refuses when even the smallest
 * does not fit. Called from `P2pStreamingEngine.ensureEngine` (`// fork:services:p2p-storage`).
 */
internal fun fitP2pCacheToStorage(context: Context, requested: P2pCacheSize): P2pCacheSize {
    val cacheRoot = File(context.cacheDir, "nuvio-engine")
    val free = runCatching { StatFs(context.cacheDir.path).availableBytes }.getOrNull() ?: return requested
    val alreadyCached = runCatching { measureP2pPayloadBytes(cacheRoot) }.getOrDefault(0L)
    val fitted = affordableCacheSize(requested, free + alreadyCached)
    if (fitted == null) {
        InAppLogger.warn("P2p/Storage", "refusing to stream: free=${free / BYTES_PER_MB}MB cached=${alreadyCached / BYTES_PER_MB}MB")
        throw P2pStreamingException(localizedP2pStorageLow())
    }
    if (fitted != requested) {
        InAppLogger.warn(
            "P2p/Storage",
            "cache reduced from ${requested.name} to ${fitted.name}: free=${free / BYTES_PER_MB}MB cached=${alreadyCached / BYTES_PER_MB}MB",
        )
        val message = localizedP2pCacheReduced((fitted.bytes / (1024L * BYTES_PER_MB)).toInt())
        storageScope.launch(Dispatchers.Main) { NuvioToastController.show(message, durationMillis = 4000L) }
    }
    return fitted
}

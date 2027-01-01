package com.nuvio.app.core.memory

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.fork.ForkAppHooks
import com.nuvio.app.features.streams.StreamSearchSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

object AppMemoryRelief {
    private var platformRelease: (() -> Unit)? = null
    private var lastWarningRelief: TimeSource.Monotonic.ValueTimeMark? = null

    fun registerPlatformRelease(release: () -> Unit) {
        platformRelease = release
    }

    fun onMemoryWarning() {
        val last = lastWarningRelief
        if (last != null && last.elapsedNow() < WARNING_RELIEF_INTERVAL) return
        lastWarningRelief = TimeSource.Monotonic.markNow()
        MetaDetailsRepository.trimCachedMetadata()
        StreamSearchSessions.releaseIdleSessions()
        platformRelease?.invoke()
    }

    fun beforePlayback() {
        MetaDetailsRepository.trimCachedMetadata()
        StreamSearchSessions.releaseIdleSessions()
    }

    fun beforeSourceScraping() {
        ForkAppHooks.stopHeroTrailer() // fork:app:hero-trailer
        MetaDetailsRepository.trimCachedMetadata()
        // fork:perf:relief-off-main - the cache clear and the full GC no longer stall the frame that opens Streams.
        val release = platformRelease ?: return
        reliefScope.launch { release() }
    }
}

private val reliefScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private val WARNING_RELIEF_INTERVAL = 10.seconds

package com.nuvio.app.features.downloads

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile

/**
 * Runs [load] once for callers on any thread. [isLoaded] turns true only after [load] returned, so a thread that sees
 * it set also sees what the load published; every other caller waits on the lock until the load is done. A call made
 * by [load] itself returns at once (it would otherwise wait for itself). A load that throws leaves it unloaded, so the
 * next call tries again.
 */
internal class LoadOnce(private val load: () -> Unit) {
    private val guard = SynchronizedObject()
    private var loading = false

    @Volatile
    var isLoaded = false
        private set

    fun ensure() {
        if (isLoaded) return
        synchronized(guard) {
            if (isLoaded || loading) return
            loading = true
            try {
                load()
                isLoaded = true
            } finally {
                loading = false
            }
        }
    }

    fun reset() {
        isLoaded = false
    }
}

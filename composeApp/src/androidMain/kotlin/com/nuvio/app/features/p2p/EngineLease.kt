package com.nuvio.app.features.p2p

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One shared engine for as long as someone holds it: created by the first [acquire], shut down by the
 * release of the last holder.
 *
 * The shutdown runs under [lock], so a holder that arrives while the old engine is still flushing
 * waits for it before [create] opens the same state and cache folders again.
 * [onIdle] runs under the lock just before the shutdown.
 */
internal class EngineLease<E : Any>(
    private val lock: Mutex,
    private val create: suspend () -> E,
    private val shutdown: suspend (E) -> Unit,
    private val onIdle: () -> Unit = {},
) {
    private var current: E? = null
    private var holders = 0

    suspend fun acquire(): E = lock.withLock {
        val engine = current ?: create().also { current = it }
        holders++
        engine
    }

    suspend fun release(engine: E) {
        lock.withLock {
            holders--
            if (holders == 0 && current === engine) {
                current = null
                onIdle()
                runCatching { shutdown(engine) }
            }
        }
    }
}

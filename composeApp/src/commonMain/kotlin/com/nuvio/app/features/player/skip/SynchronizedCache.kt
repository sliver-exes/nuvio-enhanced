package com.nuvio.app.features.player.skip

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** A map the skip lookups share across dispatchers (in-app player, external launch, prefetch). */
internal class SynchronizedCache<K, V> {
    private val lock = SynchronizedObject()
    private val entries = HashMap<K, V>()

    operator fun get(key: K): V? = synchronized(lock) { entries[key] }

    operator fun set(key: K, value: V) {
        synchronized(lock) { entries[key] = value }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}

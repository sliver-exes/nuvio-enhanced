package com.nuvio.app.features.trakt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertFalse

class TraktInFlightCleanupTest {
    @Test
    fun `cleanup in a cancelled owner still removes the entry once the mutex is free`() = runBlocking {
        val mutex = Mutex()
        val map = mutableMapOf("show" to "flight")
        mutex.lock()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                withContext(NonCancellable) { removeFromGuardedMap(mutex, map, "show") }
            }
        }
        owner.cancel()
        mutex.unlock()
        owner.join()
        assertFalse(map.containsKey("show"))
    }
}

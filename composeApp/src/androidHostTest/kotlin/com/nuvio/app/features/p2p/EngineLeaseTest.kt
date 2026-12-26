package com.nuvio.app.features.p2p

import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class EngineLeaseTest {
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private var created = 0

    private fun newLease(onShutdownStarted: () -> Unit = {}) = EngineLease(
        lock = Mutex(),
        create = { "engine-${++created}".also { events += "create $it" } },
        shutdown = { engine ->
            events += "shutdown begin $engine"
            onShutdownStarted()
            delay(100)
            events += "shutdown end $engine"
        },
        onIdle = { events += "idle" },
    )

    @Test
    fun holdersShareOneEngineAndTheLastReleaseShutsItDown() = runBlocking {
        val lease = newLease()
        val first = lease.acquire()
        val second = lease.acquire()
        assertSame(first, second)
        lease.release(first)
        assertEquals(listOf("create engine-1"), events)
        lease.release(second)
        assertEquals(
            listOf("create engine-1", "idle", "shutdown begin engine-1", "shutdown end engine-1"),
            events,
        )
    }

    @Test
    fun aNewEngineIsNotCreatedUntilTheOldOneHasFinishedShuttingDown() = runBlocking {
        val shutdownStarted = CompletableDeferred<Unit>()
        val lease = newLease { shutdownStarted.complete(Unit) }
        val old = lease.acquire()
        val releasing = launch(Dispatchers.Default) { lease.release(old) }
        shutdownStarted.await()
        val next = async(Dispatchers.Default) { lease.acquire() }

        assertEquals("engine-2", next.await())
        releasing.join()
        assertEquals(
            listOf(
                "create engine-1",
                "idle",
                "shutdown begin engine-1",
                "shutdown end engine-1",
                "create engine-2",
            ),
            events,
        )
    }

    @Test
    fun aFailingShutdownStillLetsTheNextHolderStartFresh() = runBlocking {
        var failures = 0
        val lease = EngineLease(
            lock = Mutex(),
            create = { "engine-${++created}" },
            shutdown = { failures++; error("native shutdown failed") },
        )
        lease.release(lease.acquire())
        assertEquals("engine-2", lease.acquire())
        assertEquals(1, failures)
    }
}

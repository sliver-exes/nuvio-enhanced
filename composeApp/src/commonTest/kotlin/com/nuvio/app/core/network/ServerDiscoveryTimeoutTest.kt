package com.nuvio.app.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerDiscoveryTimeoutTest {
    @Test
    fun `timeout becomes a connection failure instead of a cancellation`() = runBlocking {
        val error = assertFailsWith<ServerDiscoveryException> {
            guardedRequest<Unit>(50L) { awaitCancellation() }
        }
        assertEquals(ServerDiscoveryFailure.ConnectionFailed, error.failure)
    }

    @Test
    fun `real cancellation is still rethrown`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            guardedRequest<Unit>(60_000L) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancel()
        val error = runCatching { job.await() }.exceptionOrNull()
        assertTrue(error is CancellationException && error !is ServerDiscoveryException)
    }

    @Test
    fun `other failures map to connection failed`() = runBlocking {
        val error = assertFailsWith<ServerDiscoveryException> {
            guardedRequest<Unit>(1_000L) { error("boom") }
        }
        assertEquals(ServerDiscoveryFailure.ConnectionFailed, error.failure)
    }
}

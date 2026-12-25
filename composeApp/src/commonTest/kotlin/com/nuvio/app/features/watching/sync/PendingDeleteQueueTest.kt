package com.nuvio.app.features.watching.sync

import com.nuvio.app.core.auth.AuthState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PendingDeleteQueueTest {

    @Test
    fun `removals are not queued without a Nuvio Sync account`() {
        assertTrue(AuthState.Unauthenticated.hasNoNuvioSyncUpstream())
        assertTrue(AuthState.Authenticated("u", null, isAnonymous = true).hasNoNuvioSyncUpstream())
    }

    @Test
    fun `removals are queued for a signed in or still loading session`() {
        assertFalse(AuthState.Authenticated("u", "a@b.c", isAnonymous = false).hasNoNuvioSyncUpstream())
        assertFalse(AuthState.Loading.hasNoNuvioSyncUpstream())
    }

    @Test
    fun `the queue keeps the newest entries`() {
        val queue = linkedMapOf<String, Int>()
        repeat(MAX_PENDING_NUVIO_DELETES + 3) { queue["k$it"] = it }
        queue.trimToNewest()

        assertEquals(MAX_PENDING_NUVIO_DELETES, queue.size)
        assertEquals("k3", queue.keys.first())
        assertEquals("k${MAX_PENDING_NUVIO_DELETES + 2}", queue.keys.last())
    }

    @Test
    fun `a short queue is left alone`() {
        val queue = linkedMapOf("a" to 1, "b" to 2)
        queue.trimToNewest(max = 5)
        assertEquals(listOf("a", "b"), queue.keys.toList())
    }
}

package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkHoldCounterTest {
    @Test
    fun firstAcquireLocksAndLastReleaseUnlocks() {
        val counter = NetworkHoldCounter()
        assertTrue(counter.acquire("player"))
        assertFalse(counter.acquire("download"))
        assertFalse(counter.release("player"))
        assertTrue(counter.held)
        assertTrue(counter.release("download"))
        assertFalse(counter.held)
    }

    @Test
    fun sameTagIsCounted() {
        val counter = NetworkHoldCounter()
        counter.acquire("player")
        counter.acquire("player")
        assertFalse(counter.release("player"))
        assertTrue(counter.release("player"))
    }

    @Test
    fun unmatchedReleaseIsIgnored() {
        val counter = NetworkHoldCounter()
        assertFalse(counter.release("player"))
        counter.acquire("a")
        assertFalse(counter.release("b"))
        assertTrue(counter.held)
    }
}

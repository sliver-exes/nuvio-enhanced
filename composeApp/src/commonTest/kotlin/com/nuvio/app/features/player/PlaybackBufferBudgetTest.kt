package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackBufferBudgetTest {
    private val gib = 1024L * 1024L * 1024L
    private val mib = 1024L * 1024L

    private fun android(ramGib: Double, heapMib: Long = 512) =
        playbackBufferBudget((ramGib * gib).toLong(), heapMib * mib, PlaybackBufferPlatform.Android)

    private fun ios(ramGib: Double) =
        playbackBufferBudget((ramGib * gib).toLong(), 256 * mib, PlaybackBufferPlatform.Ios)

    @Test
    fun androidTiers() {
        assertEquals(256 * mib, android(4.0).offHeapBytes)
        assertEquals(256 * mib, android(6.0).offHeapBytes)
        assertEquals(512 * mib, android(6.01).offHeapBytes)
        assertEquals(512 * mib, android(8.0).offHeapBytes)
        assertEquals(gib, android(8.01).offHeapBytes)
        assertEquals(gib, android(16.0).offHeapBytes)
    }

    @Test
    fun iosTiers() {
        assertEquals(96 * mib, ios(3.0).offHeapBytes)
        assertEquals(96 * mib, ios(4.5).offHeapBytes)
        assertEquals(128 * mib, ios(6.0).offHeapBytes)
        assertEquals(256 * mib, ios(8.0).offHeapBytes)
        assertEquals(256 * mib, ios(16.0).offHeapBytes)
    }

    @Test
    fun onHeapIsAtMostThirdOfHeapMax() {
        for (heap in listOf(0L, 1L, 100L * mib, 512L * mib, 1024L * mib)) {
            val budget = playbackBufferBudget(8 * gib, heap, PlaybackBufferPlatform.Android)
            assertTrue(budget.onHeapBytes <= heap / 3L)
            assertTrue(budget.onHeapBytes >= 0L)
        }
        assertEquals(512L * mib / 3L, android(8.0).onHeapBytes)
    }
}

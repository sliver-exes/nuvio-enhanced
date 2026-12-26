package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class LoopbackBufferCapTest {
    private val third512MbHeap = 170 * 1024 * 1024

    @Test
    fun aTorrentSourceNeverBuffersMoreThanTheCapOnTheHeap() {
        assertEquals(LOOPBACK_ON_HEAP_CAP_BYTES, loopbackOnHeapCap(third512MbHeap, loopbackSource = true))
    }

    @Test
    fun otherSourcesKeepTheirTarget() {
        assertEquals(third512MbHeap, loopbackOnHeapCap(third512MbHeap, loopbackSource = false))
    }

    @Test
    fun aSmallerDefaultIsNotRaisedToTheCap() {
        val small = 20 * 1024 * 1024
        assertEquals(small, loopbackOnHeapCap(small, loopbackSource = true))
    }
}

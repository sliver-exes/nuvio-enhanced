package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals

class P2pFormatTest {
    @Test
    fun speedKeepsTheCorrectTenthDigit() {
        assertEquals("1.2 MB/s", formatP2pSpeed((1.2 * 1_048_576).toLong() + 1))
        assertEquals("2.3 MB/s", formatP2pSpeed((2.3 * 1_048_576).toLong() + 1))
        assertEquals("2.8 MB/s", formatP2pSpeed((2.8 * 1_048_576).toLong() + 1))
    }

    @Test
    fun sizeKeepsTheCorrectTenthDigit() {
        assertEquals("1.2 MB", formatP2pMegabytes((1.2 * 1_048_576).toLong() + 1))
        assertEquals("10.0 MB", formatP2pMegabytes(10L * 1_048_576))
    }
}

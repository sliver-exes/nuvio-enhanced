package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceStartupCountdownTest {

    @Test
    fun plainSourceStartsImmediately() {
        assertTrue(shouldStartSourceStartupCountdown(awaitingP2pUrl = false, p2pResolvedSourceUrl = null))
    }

    @Test
    fun torrentWaitsForLoopbackUrl() {
        assertFalse(shouldStartSourceStartupCountdown(awaitingP2pUrl = true, p2pResolvedSourceUrl = null))
    }

    @Test
    fun torrentStartsOnceUrlResolved() {
        assertTrue(shouldStartSourceStartupCountdown(awaitingP2pUrl = true, p2pResolvedSourceUrl = "http://127.0.0.1:1/x"))
    }
}

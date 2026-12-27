package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoadOnceTest {
    @Test
    fun itIsNotLoadedWhileTheLoadRunsAndLoadedAfterIt() {
        var seenDuringLoad: Boolean? = null
        lateinit var once: LoadOnce
        once = LoadOnce { seenDuringLoad = once.isLoaded }
        assertFalse(once.isLoaded)
        once.ensure()
        assertEquals(false, seenDuringLoad)
        assertTrue(once.isLoaded)
    }

    @Test
    fun theLoadRunsOnceAndACallFromInsideItReturnsAtOnce() {
        var runs = 0
        lateinit var once: LoadOnce
        once = LoadOnce {
            runs++
            once.ensure()
        }
        once.ensure()
        once.ensure()
        assertEquals(1, runs)
    }

    @Test
    fun aFailedLoadIsTriedAgainAndNeverReportedAsLoaded() {
        var fail = true
        var runs = 0
        val once = LoadOnce {
            runs++
            if (fail) error("disk")
        }
        assertFailsWith<IllegalStateException> { once.ensure() }
        assertFalse(once.isLoaded)
        fail = false
        once.ensure()
        assertTrue(once.isLoaded)
        assertEquals(2, runs)
    }

    @Test
    fun aResetLoadsAgain() {
        var runs = 0
        val once = LoadOnce { runs++ }
        once.ensure()
        once.reset()
        once.ensure()
        assertEquals(2, runs)
    }
}

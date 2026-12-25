package com.nuvio.app.core.memory

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class IdleCatchUpTest {
    @AfterTest
    fun leaveIdle() {
        while (PlaybackActivity.isActive) PlaybackActivity.exit()
    }

    @Test
    fun runsRightAwayWhenNothingIsPlaying() = runTest {
        val catchUp = IdleCatchUp(backgroundScope)
        var runs = 0
        catchUp.run { runs++ }
        assertEquals(1, runs)
    }

    @Test
    fun parksWhilePlayingAndRunsOnceAfterExit() = runTest {
        val catchUp = IdleCatchUp(backgroundScope)
        var runs = 0
        PlaybackActivity.enter()
        catchUp.run { runs++ }
        catchUp.run { runs++ }
        catchUp.run { runs++ }
        advanceUntilIdle()
        assertEquals(0, runs)

        PlaybackActivity.exit()
        advanceUntilIdle()
        assertEquals(1, runs)
    }
}

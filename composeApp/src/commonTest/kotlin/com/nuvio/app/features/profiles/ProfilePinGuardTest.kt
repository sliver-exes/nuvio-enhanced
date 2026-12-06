package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfilePinGuardTest {
    private val locked = NuvioProfile(profileIndex = 2, pinEnabled = true)
    private val open = NuvioProfile(profileIndex = 3)

    @Test
    fun `restored Main gate is reset when nothing was selected in this process`() {
        assertTrue(shouldResetRestoredGate(gateIsMain = true, selectedThisProcess = false))
        assertFalse(shouldResetRestoredGate(gateIsMain = true, selectedThisProcess = true))
        assertFalse(shouldResetRestoredGate(gateIsMain = false, selectedThisProcess = false))
    }

    @Test
    fun `only a locked existing profile needs unlock before editing`() {
        assertTrue(profileEditRequiresUnlock(locked))
        assertFalse(profileEditRequiresUnlock(open))
        assertFalse(profileEditRequiresUnlock(null))
    }

    @Test
    fun `changing a locked profile PIN needs the current PIN`() {
        assertTrue(pinChangeMissingCurrentPin(locked, null))
        assertTrue(pinChangeMissingCurrentPin(locked, ""))
        assertFalse(pinChangeMissingCurrentPin(locked, "1234"))
        assertFalse(pinChangeMissingCurrentPin(open, null))
    }

    @Test
    fun `offline attempts lock out after the free attempts with growing delay`() {
        var state = PinAttemptState()
        repeat(PIN_FREE_ATTEMPTS - 1) { state = state.afterFailure(nowMs = 0L) }
        assertEquals(0, state.remainingLockSeconds(nowMs = 0L))

        state = state.afterFailure(nowMs = 0L)
        assertEquals(PIN_BASE_LOCK_SECONDS, state.remainingLockSeconds(nowMs = 0L))
        assertEquals(0, state.remainingLockSeconds(nowMs = PIN_BASE_LOCK_SECONDS * 1000L))

        state = state.afterFailure(nowMs = 0L)
        assertEquals(PIN_BASE_LOCK_SECONDS * 2, state.remainingLockSeconds(nowMs = 0L))
    }

    @Test
    fun `offline lockout is capped`() {
        var state = PinAttemptState()
        repeat(60) { state = state.afterFailure(nowMs = 0L) }
        assertEquals(PIN_MAX_LOCK_SECONDS, state.remainingLockSeconds(nowMs = 0L))
    }
}

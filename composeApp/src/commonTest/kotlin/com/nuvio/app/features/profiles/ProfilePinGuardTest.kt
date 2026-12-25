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
    fun `restored edit looks the profile up by saved index and skips locked ones`() {
        val all = listOf(locked, open)
        assertEquals(open, restoredEditProfile(3, all))
        assertEquals(null, restoredEditProfile(2, all))
        assertEquals(null, restoredEditProfile(9, all))
        assertEquals(null, restoredEditProfile(null, all))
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

    private fun lockedState(nowMs: Long, uptimeMs: Long): PinAttemptState {
        var state = PinAttemptState()
        repeat(PIN_FREE_ATTEMPTS) { state = state.afterFailure(nowMs, uptimeMs) }
        return state
    }

    @Test
    fun `moving the clock forward does not end a lock within the same boot`() {
        val state = lockedState(nowMs = 1_000_000L, uptimeMs = 50_000L)
        // The date jumps a day ahead but only ten seconds of uptime passed.
        val remaining = state.remainingLockSeconds(nowMs = 1_000_000L + 86_400_000L, uptimeMs = 60_000L)
        assertEquals(PIN_BASE_LOCK_SECONDS - 10, remaining)
        assertEquals(0, state.remainingLockSeconds(nowMs = 1_000_000L + 86_400_000L, uptimeMs = 50_000L + PIN_BASE_LOCK_SECONDS * 1000L))
    }

    @Test
    fun `turning the clock back does not shorten a lock`() {
        val state = lockedState(nowMs = 1_000_000L, uptimeMs = -1L)
        assertEquals(PIN_BASE_LOCK_SECONDS, state.remainingLockSeconds(nowMs = 0L))
    }

    @Test
    fun `after a reboot the lock falls back to the wall clock`() {
        val state = lockedState(nowMs = 1_000_000L, uptimeMs = 500_000L)
        assertEquals(10, state.remainingLockSeconds(nowMs = 1_020_000L, uptimeMs = 1_000L))
        assertEquals(0, state.remainingLockSeconds(nowMs = 1_030_000L, uptimeMs = 1_000L))
    }

    @Test
    fun `a reboot is told by the boot id even when the new uptime is larger`() {
        var state = PinAttemptState()
        repeat(PIN_FREE_ATTEMPTS) { state = state.afterFailure(nowMs = 1_000_000L, uptimeMs = 1_000L, bootId = "41") }
        val later = 1_000_000L + 86_400_000L
        // Same boot: the uptime still counts the lock down after the date was moved forward.
        assertEquals(PIN_BASE_LOCK_SECONDS - 10, state.remainingLockSeconds(later, uptimeMs = 11_000L, bootId = "41"))
        // New boot with a longer uptime than at the lock: only the wall clock counts.
        assertEquals(0, state.remainingLockSeconds(later, uptimeMs = 11_000L, bootId = "42"))
    }

    @Test
    fun `an unknown boot id keeps the uptime rule`() {
        var state = PinAttemptState()
        repeat(PIN_FREE_ATTEMPTS) { state = state.afterFailure(nowMs = 1_000_000L, uptimeMs = 1_000L) }
        val later = 1_000_000L + 86_400_000L
        assertEquals(PIN_BASE_LOCK_SECONDS - 10, state.remainingLockSeconds(later, uptimeMs = 11_000L, bootId = "42"))
    }
}

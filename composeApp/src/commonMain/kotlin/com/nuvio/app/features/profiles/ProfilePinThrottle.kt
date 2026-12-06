package com.nuvio.app.features.profiles

import kotlinx.serialization.Serializable

// Offline verification has no server to rate-limit it, so the device enforces its own lockout.
internal const val PIN_FREE_ATTEMPTS = 5
internal const val PIN_BASE_LOCK_SECONDS = 30
internal const val PIN_MAX_LOCK_SECONDS = 3600

// Stored beside the PIN cache under an index no real profile uses.
internal const val PIN_ATTEMPT_STORAGE_OFFSET = 1000

@Serializable
internal data class PinAttemptState(
    val failures: Int = 0,
    val lockedUntilMs: Long = 0L,
)

internal fun PinAttemptState.remainingLockSeconds(nowMs: Long): Int {
    val remainingMs = lockedUntilMs - nowMs
    return if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()
}

internal fun PinAttemptState.afterFailure(nowMs: Long): PinAttemptState {
    val failures = failures + 1
    val over = failures - PIN_FREE_ATTEMPTS
    if (over < 0) return copy(failures = failures)
    val seconds = (PIN_BASE_LOCK_SECONDS.toLong() shl over.coerceAtMost(7))
        .coerceAtMost(PIN_MAX_LOCK_SECONDS.toLong())
    return PinAttemptState(failures = failures, lockedUntilMs = nowMs + seconds * 1000L)
}

package com.nuvio.app.features.profiles

import kotlinx.serialization.Serializable

// Offline verification has no server to rate-limit it, so the device enforces its own lockout.
internal const val PIN_FREE_ATTEMPTS = 5
internal const val PIN_BASE_LOCK_SECONDS = 30
internal const val PIN_MAX_LOCK_SECONDS = 3600

// Stored beside the PIN cache under an index no real profile uses.
internal const val PIN_ATTEMPT_STORAGE_OFFSET = 1000

// Time since the device booted, or -1 when it cannot be read. Unlike the wall clock it cannot
// be moved by the user, so a lock measured with it survives a changed system date.
internal expect fun bootUptimeMs(): Long

// Changes on every reboot, or empty when the platform cannot tell. The uptime alone cannot show a
// reboot once the device has been up longer than it was when the lock started.
internal expect fun bootId(): String

@Serializable
internal data class PinAttemptState(
    val failures: Int = 0,
    val lockedUntilMs: Long = 0L,
    // Latest wall-clock time seen on a failed attempt. A clock that is now earlier than this
    // has been turned back, and must not shorten the lock.
    val lastSeenMs: Long = 0L,
    // How long the current lock lasts, and the boot uptime it started at (-1 = unknown).
    val lockMs: Long = 0L,
    val lockedAtUptimeMs: Long = -1L,
    // The boot the lock started in; empty for locks saved before this was recorded.
    val lockedBootId: String = "",
)

internal fun PinAttemptState.remainingLockSeconds(nowMs: Long, uptimeMs: Long = -1L, bootId: String = ""): Int {
    val wallRemainingMs = lockedUntilMs - maxOf(nowMs, lastSeenMs)
    // Within the same boot the uptime clock still counts down the lock when the date was
    // moved forward. After a reboot only the wall clock is left; without a boot id on either
    // side a reboot is told by the uptime being lower than it was.
    val sameBoot = uptimeMs >= 0L && lockedAtUptimeMs >= 0L && uptimeMs >= lockedAtUptimeMs &&
        (bootId.isEmpty() || lockedBootId.isEmpty() || bootId == lockedBootId)
    val uptimeRemainingMs = if (sameBoot) lockMs - (uptimeMs - lockedAtUptimeMs) else 0L
    val remainingMs = maxOf(wallRemainingMs, uptimeRemainingMs)
    return if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()
}

internal fun PinAttemptState.afterFailure(nowMs: Long, uptimeMs: Long = -1L, bootId: String = ""): PinAttemptState {
    val failures = failures + 1
    val seen = maxOf(nowMs, lastSeenMs)
    val over = failures - PIN_FREE_ATTEMPTS
    if (over < 0) return copy(failures = failures, lastSeenMs = seen)
    val seconds = (PIN_BASE_LOCK_SECONDS.toLong() shl over.coerceAtMost(7))
        .coerceAtMost(PIN_MAX_LOCK_SECONDS.toLong())
    return PinAttemptState(
        failures = failures,
        lockedUntilMs = seen + seconds * 1000L,
        lastSeenMs = seen,
        lockMs = seconds * 1000L,
        lockedAtUptimeMs = uptimeMs,
        lockedBootId = bootId,
    )
}

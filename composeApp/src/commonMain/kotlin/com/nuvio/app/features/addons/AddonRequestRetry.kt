package com.nuvio.app.features.addons

import com.nuvio.app.core.logging.InAppLogger
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val ADDON_REQUEST_ATTEMPT_TIMEOUT_MS = 20_000L
private const val ADDON_REQUEST_MAX_ATTEMPTS = 3
private const val ADDON_REQUEST_RETRY_BASE_DELAY_MS = 1_500L

/**
 * Runs one addon request with a per-attempt timeout and a short exponential backoff between
 * attempts, so a slow host fails on its own without holding up the other addons. A real
 * cancellation of the caller is rethrown; a timeout of the last attempt surfaces as a plain
 * failure rather than a cancellation.
 */
internal suspend fun <T> withAddonRequestRetry(
    tag: String,
    url: String,
    block: suspend (attempt: Int) -> T,
): T {
    var attempt = 0
    while (true) {
        attempt++
        try {
            return withTimeout(ADDON_REQUEST_ATTEMPT_TIMEOUT_MS) { block(attempt) }
        } catch (error: Throwable) {
            // A per-attempt timeout is a CancellationException too, but leaves our job active.
            currentCoroutineContext().ensureActive()
            if (attempt >= ADDON_REQUEST_MAX_ATTEMPTS) {
                if (error is TimeoutCancellationException) {
                    throw IllegalStateException("Request timed out after ${ADDON_REQUEST_ATTEMPT_TIMEOUT_MS / 1000}s", error)
                }
                throw error
            }
            InAppLogger.info(
                tag,
                "attempt $attempt failed url=${InAppLogger.redactUrl(url)}: ${InAppLogger.throwableSummary(error)}",
            )
            delay(ADDON_REQUEST_RETRY_BASE_DELAY_MS * (1L shl (attempt - 1)))
        }
    }
}

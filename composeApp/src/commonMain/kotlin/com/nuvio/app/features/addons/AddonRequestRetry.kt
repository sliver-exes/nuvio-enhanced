package com.nuvio.app.features.addons

import com.nuvio.app.core.logging.InAppLogger
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val ADDON_REQUEST_ATTEMPT_TIMEOUT_MS = 20_000L
private const val ADDON_REQUEST_MAX_ATTEMPTS = 3
// Stream scrapers (anime, torrent indexers) are routinely slow: fewer, longer attempts.
internal const val ADDON_STREAM_ATTEMPT_TIMEOUT_MS = 30_000L
internal const val ADDON_STREAM_MAX_ATTEMPTS = 2
private const val ADDON_REQUEST_RETRY_BASE_DELAY_MS = 1_500L

/** A non-2xx addon response; carries the status so the retry layer can tell 404 from 503. */
internal class AddonHttpStatusException(val status: Int, message: String, val retryAfter: String? = null) : IllegalStateException(message)

/** Deterministic client errors will not change on a retry; only 408 and 429 can. */
internal fun isRetryableAddonFailure(error: Throwable): Boolean {
    val status = (error as? AddonHttpStatusException)?.status ?: return true
    return status !in 400..499 || status == 408 || status == 429
}

/**
 * Runs one addon request with a per-attempt timeout and a short exponential backoff between
 * attempts, so a slow host fails on its own without holding up the other addons. A real
 * cancellation of the caller is rethrown; a timeout of the last attempt surfaces as a plain
 * failure rather than a cancellation.
 */
internal suspend fun <T> withAddonRequestRetry(
    tag: String,
    url: String,
    attemptTimeoutMs: Long = ADDON_REQUEST_ATTEMPT_TIMEOUT_MS,
    maxAttempts: Int = ADDON_REQUEST_MAX_ATTEMPTS,
    block: suspend (attempt: Int) -> T,
): T {
    var attempt = 0
    while (true) {
        attempt++
        try {
            return withTimeout(attemptTimeoutMs) { block(attempt) }
        } catch (error: Throwable) {
            // A per-attempt timeout is a CancellationException too, but leaves our job active.
            currentCoroutineContext().ensureActive()
            if (attempt >= maxAttempts || !isRetryableAddonFailure(error)) {
                if (error is TimeoutCancellationException) {
                    throw IllegalStateException("Request timed out after ${attemptTimeoutMs / 1000}s", error)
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

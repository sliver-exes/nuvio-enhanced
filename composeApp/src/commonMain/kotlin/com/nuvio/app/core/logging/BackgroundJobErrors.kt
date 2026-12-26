package com.nuvio.app.core.logging

import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * For the long-lived scopes that run downloads and the torrent engine. A failure nobody awaits
 * would otherwise reach the thread's default handler and end the process in the middle of a
 * playback; here it is logged (with its stack, kept on disk as an error) and the scope carries on.
 * Cancellation never reaches a handler.
 */
internal fun loggingExceptionHandler(
    tag: String,
    report: (String, Throwable) -> Unit = ::logBackgroundJobFailure,
): CoroutineExceptionHandler = CoroutineExceptionHandler { _, error -> report(tag, error) }

private fun logBackgroundJobFailure(tag: String, error: Throwable) {
    InAppLogger.error(
        tag,
        "background job failed: ${InAppLogger.throwableSummary(error)}\n${error.stackTraceToString().take(1_500)}",
    )
}

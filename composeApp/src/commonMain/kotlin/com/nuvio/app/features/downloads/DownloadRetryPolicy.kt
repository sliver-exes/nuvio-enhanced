package com.nuvio.app.features.downloads

internal const val IOS_MAX_AUTO_RETRIES = 4

/**
 * Whether an interrupted in-app transfer is picked up again. It must have written bytes since the
 * attempt began ([bytesNow] beyond [bytesAtAttemptStart]), so a source that never answers still fails.
 */
internal fun shouldRetryIosDownload(retries: Int, bytesAtAttemptStart: Long, bytesNow: Long): Boolean =
    retries < IOS_MAX_AUTO_RETRIES && bytesNow > bytesAtAttemptStart

internal fun iosRetryDelayMillis(retry: Int): Long = (1_000L shl (retry - 1).coerceIn(0, 4)).coerceAtMost(8_000L)

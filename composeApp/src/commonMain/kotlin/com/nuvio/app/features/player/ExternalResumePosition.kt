package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.parseRuntimeMinutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val RuntimeLookupTimeoutMs = 5_000L

/**
 * Trakt hands us a percentage only, so an external player would start at 0:00. When the stored
 * position is missing, derive it from the fraction and the duration (0 when either is unknown).
 */
internal fun externalResumePositionMs(positionMs: Long, progressFraction: Float?, durationMs: Long?): Long {
    if (positionMs > 0L) return positionMs
    val fraction = progressFraction?.takeIf { it > 0f && it < 1f } ?: return positionMs.coerceAtLeast(0L)
    val duration = durationMs?.takeIf { it > 0L } ?: return positionMs.coerceAtLeast(0L)
    return (duration * fraction.toDouble()).toLong()
}

/** Runtime of the episode (or the title for movies) from loaded metadata, in milliseconds. */
internal fun runtimeMsFromMeta(meta: MetaDetails, season: Int?, episode: Int?): Long? {
    val minutes = if (season != null && episode != null) {
        meta.videos.firstOrNull { it.season == season && it.episode == episode }?.runtime
            ?: parseRuntimeMinutes(meta.runtime)
    } else {
        parseRuntimeMinutes(meta.runtime)
    }
    return minutes?.takeIf { it > 0 }?.let { it * 60_000L }
}

/**
 * Fills in the resume position of a percentage-only launch by looking up the runtime.
 * Leaves the request unchanged when it already has a position or the runtime is unknown.
 */
internal suspend fun withRuntimeResolvedResume(
    request: ExternalPlayerPlaybackRequest,
    progressFraction: Float?,
    metaType: String,
    metaId: String,
): ExternalPlayerPlaybackRequest {
    if (request.resumePositionMs > 0L || (progressFraction ?: 0f) <= 0f) return request
    if (request.durationMs != null || metaId.isBlank()) return request
    var runtimeMs: Long? = null
    try {
        runtimeMs = withTimeoutOrNull(RuntimeLookupTimeoutMs) {
            MetaDetailsRepository.fetch(type = metaType, id = metaId)
                ?.let { meta -> runtimeMsFromMeta(meta, request.season, request.episode) }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        runtimeMs = null
    }
    if (runtimeMs == null) return request
    return request.copy(
        resumePositionMs = externalResumePositionMs(request.resumePositionMs, progressFraction, runtimeMs),
    )
}

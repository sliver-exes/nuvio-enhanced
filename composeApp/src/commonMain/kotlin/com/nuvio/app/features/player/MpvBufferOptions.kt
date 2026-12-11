package com.nuvio.app.features.player

/**
 * The Buffer page values as mpv cache options. mpv has one `cache-pause-wait` for both the first start and
 * every stall (options.rst), so the Android "Start Buffer" value has no iOS counterpart and the page hides it.
 *
 *  - [readaheadSeconds] is `cache-secs` and `demuxer-readahead-secs`.
 *  - [resumeBelowSeconds] is `demuxer-hysteresis-secs`: once the limit is reached, reading resumes when this
 *    much is left ahead of the playback position, like ExoPlayer's min buffer.
 *  - [rebufferSeconds] is `cache-pause-wait`.
 *  - [backBufferSeconds] becomes `demuxer-max-back-bytes` through the stream's average bitrate.
 *  - [maxBytes] is `demuxer-max-bytes`.
 */
internal data class MpvBufferOptions(
    val readaheadSeconds: Int,
    val resumeBelowSeconds: Int,
    val rebufferSeconds: Int,
    val backBufferSeconds: Int,
    val maxBytes: Long,
)

private const val MIB = 1024L * 1024L

/** Same ordering rule as the Android load control: min is at least the stall buffer, max at least min. */
internal fun PlayerSettingsUiState.mpvBufferOptions(targetLimitMb: Int): MpvBufferOptions? {
    if (!customPlaybackBuffersEnabled) return null
    val minSeconds = maxOf(playbackMinBufferSeconds, playbackRebufferSeconds)
    return MpvBufferOptions(
        readaheadSeconds = maxOf(playbackMaxBufferSeconds, minSeconds),
        resumeBelowSeconds = minSeconds,
        rebufferSeconds = playbackRebufferSeconds,
        backBufferSeconds = playbackBackBufferSeconds,
        maxBytes = playbackTargetBufferMb.coerceAtMost(targetLimitMb) * MIB,
    )
}

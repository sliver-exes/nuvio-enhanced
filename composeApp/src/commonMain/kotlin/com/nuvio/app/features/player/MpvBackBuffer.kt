package com.nuvio.app.features.player

/**
 * Seconds of video mpv keeps behind the playhead by default. mpv's back cache is a budget of its own, apart
 * from the forward one: `--demuxer-max-back-bytes` "controls how much past data the demuxer is allowed to
 * preserve" and the total is the sum of it and `--demuxer-max-bytes` (mpv options.rst, `--demuxer-max-back-bytes`
 * and `--demuxer-donate-buffer`). A bigger back buffer therefore never starves the forward cache, unlike
 * ExoPlayer, whose byte target covers both (which is why ExoPlayer keeps its 10 s).
 */
internal const val DEFAULT_BACK_BUFFER_SECONDS = 60

/**
 * `demuxer-max-back-bytes` for [seconds] of a file of [fileSizeBytes] that lasts [durationSec] (mpv has no
 * time based back buffer, so the file's average bitrate converts it), never below [floorBytes], the fixed
 * value the player used before, and never above [capBytes], which bounds memory. Null while the file size
 * or the duration is unknown: the fixed value stays.
 */
internal fun mpvBackBufferBytes(
    fileSizeBytes: Double,
    durationSec: Double,
    seconds: Int = DEFAULT_BACK_BUFFER_SECONDS,
    floorBytes: Long,
    capBytes: Long,
): Long? {
    if (fileSizeBytes <= 0.0 || durationSec <= 0.0) return null
    val wanted = (fileSizeBytes / durationSec * seconds).toLong()
    return wanted.coerceIn(floorBytes, maxOf(floorBytes, capBytes))
}

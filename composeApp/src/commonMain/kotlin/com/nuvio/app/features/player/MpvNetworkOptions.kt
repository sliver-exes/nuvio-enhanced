package com.nuvio.app.features.player

/**
 * libmpv options that keep an http(s) stream alive across a dropped connection.
 *
 * - `stream-lavf-o` sets AVOptions on streams libmpv opens through libavformat (mpv manual,
 *   DOCS/man/options.rst). The http protocol's own options are `reconnect` (reconnect after a
 *   disconnect before EOF), `reconnect_streamed`, `reconnect_on_network_error` and
 *   `reconnect_delay_max` (FFmpeg libavformat/http.c, release/7.1). Unknown options are ignored.
 * - FFmpeg retries after 0, 1, 3, 7, 15, 31, 63 s and gives up once the next delay would pass
 *   `reconnect_delay_max` (http.c, http_read_stream), so 120 keeps trying for about two minutes.
 *   After that the engine's stall watchdog reopens the source at the same position.
 * - `network-timeout` (default 60 s, mpv manual) ends a read on a dead connection; a shorter one
 *   starts the reconnect sooner. Loopback servers (rclone serve, torrent and Usenet engines) can hold
 *   a first byte for a long time, so they keep the default.
 */
internal object MpvNetworkOptions {
    const val RECONNECT_DELAY_MAX_SECONDS = 120
    const val NETWORK_TIMEOUT_SECONDS = 15

    val streamLavfOptions: String =
        "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1," +
            "reconnect_delay_max=$RECONNECT_DELAY_MAX_SECONDS"

    /** The per-file `network-timeout` value for [url], or null to keep libmpv's default. */
    fun networkTimeoutSeconds(url: String, loopback: Boolean): Int? {
        val scheme = url.trim().substringBefore("://", "").lowercase()
        return if ((scheme == "http" || scheme == "https") && !loopback) NETWORK_TIMEOUT_SECONDS else null
    }
}

/** What the mpv stall watchdog does when a network source stops moving. */
internal enum class MpvStallAction { ReportError, ReloadAtPosition }

internal fun mpvStallAction(networkSource: Boolean): MpvStallAction =
    if (networkSource) MpvStallAction.ReloadAtPosition else MpvStallAction.ReportError

/**
 * The unlimited reconnect (ffmpeg reconnect options, stall reload) applies to a network source only after
 * it started playing. Before that a dead source reports its error so the next source is tried.
 */
internal fun mpvReconnectsForever(networkSource: Boolean, sourceRendered: Boolean): Boolean =
    networkSource && sourceRendered

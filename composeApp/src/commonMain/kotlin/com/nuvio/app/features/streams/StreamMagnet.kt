package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.encodePathSegment

/**
 * A magnet URI for a torrent pick, for "copy link" when there is no direct URL: the addon's own
 * magnet when it gave one, else one built from the info hash, with the file name as `dn` and the
 * addon's trackers as `tr`. Null when the stream is no torrent.
 */
internal fun StreamItem.magnetUri(): String? {
    torrentMagnetUri?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    clientResolve?.magnetUri?.trim()?.takeIf { it.startsWith("magnet:", ignoreCase = true) }?.let { return it }
    val hash = p2pInfoHash ?: return null
    val name = behaviorHints.filename?.takeIf { it.isNotBlank() }
        ?: clientResolve?.filename?.takeIf { it.isNotBlank() }
        ?: clientResolve?.torrentName?.takeIf { it.isNotBlank() }
    val trackers = (p2pTrackers + clientResolve?.sources.orEmpty().map { it.removePrefix("tracker:") }
        .filter { it.contains("://") }).distinct()
    return buildString {
        append("magnet:?xt=urn:btih:").append(hash)
        if (name != null) append("&dn=").append(encodePathSegment(name))
        trackers.forEach { append("&tr=").append(encodePathSegment(it)) }
    }
}

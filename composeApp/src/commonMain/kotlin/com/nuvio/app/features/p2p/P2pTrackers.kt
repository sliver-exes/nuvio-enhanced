package com.nuvio.app.features.p2p

/** Public trackers added to every magnet, so a torrent whose addon lists none or dead ones still finds peers. */
internal val P2P_PUBLIC_TRACKERS = listOf(
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://exodus.desync.com:6969/announce",
    "udp://tracker.openbittorrent.com:6969/announce",
    "udp://tracker.moeking.me:6969/announce",
    "udp://explodie.org:6969/announce",
    "udp://tracker.dler.org:6969/announce",
    "udp://tracker-udp.gbitt.info:80/announce",
    "udp://zer0day.ch:1337/announce",
    "udp://tracker.publictracker.xyz:6969/announce",
    "udp://udp.tracker.projectk.org:23333/announce",
    "udp://tracker.tryhackx.org:6969/announce",
    "udp://tracker.theoks.net:6969/announce",
    "udp://tracker.startwork.cv:1337/announce",
    "udp://tracker.qu.ax:6969/announce",
    "udp://tracker.plx.im:6969/announce",
    "udp://tracker.nyaa.vc:6969/announce",
    "udp://tracker.iperson.xyz:6969/announce",
    "udp://tracker.gmi.gd:6969/announce",
    "udp://tracker.fnix.net:6969/announce",
    "udp://tracker.flatuslifir.is:6969/announce",
    "udp://tracker.ducks.party:1984/announce",
    "udp://tracker.bluefrog.pw:2710/announce",
    "http://tracker.renfei.net:8080/announce",
    "https://tracker.gbitt.info:443/announce",
    "http://tracker.opentrackr.org:1337/announce",
)

/** The native engine rejects magnets over 16 KiB; this keeps the tracker part far below that. */
internal const val P2P_MAX_TRACKERS = 64

private val TRACKER_SCHEMES = listOf("udp://", "http://", "https://", "wss://", "ws://")

/**
 * Tracker URLs from every place an addon can put them: `tracker:` entries of a stream's `sources`
 * (`dht:` entries carry no tracker and are dropped), `tr=` parameters of magnet links, and plain
 * URLs. The first occurrence wins, so the addon's own order is kept and the [fallback] list comes
 * last; duplicates are matched ignoring case and a trailing slash.
 */
internal fun mergeP2pTrackers(
    vararg candidates: Iterable<String>,
    fallback: List<String> = emptyList(),
    limit: Int = P2P_MAX_TRACKERS,
): List<String> {
    val seen = HashSet<String>()
    val merged = ArrayList<String>()
    fun add(raw: String) {
        for (tracker in expandTrackerCandidate(raw)) {
            if (merged.size < limit && seen.add(tracker.lowercase().trimEnd('/'))) merged += tracker
        }
    }
    candidates.forEach { list -> list.forEach(::add) }
    fallback.forEach(::add)
    return merged
}

private fun expandTrackerCandidate(raw: String): List<String> {
    val value = raw.trim()
    if (value.startsWith("magnet:", ignoreCase = true)) return extractMagnetTrackers(value)
    val url = value.removePrefix("tracker:").trim()
    return if (TRACKER_SCHEMES.any { url.startsWith(it, ignoreCase = true) }) listOf(url) else emptyList()
}

/** The decoded `tr` parameters of a magnet link. */
internal fun extractMagnetTrackers(magnet: String?): List<String> {
    val query = magnet?.substringAfter('?', "")?.takeIf { it.isNotEmpty() } ?: return emptyList()
    return query.split('&')
        .filter { it.startsWith("tr=", ignoreCase = true) || it.startsWith("tr.", ignoreCase = true) }
        .map { percentDecode(it.substringAfter('=', "")) }
        .filter { url -> TRACKER_SCHEMES.any { url.startsWith(it, ignoreCase = true) } }
}

private fun percentDecode(value: String): String {
    val bytes = value.encodeToByteArray()
    val out = ByteArray(bytes.size)
    var length = 0
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i].toInt()
        if (b == '%'.code && i + 2 < bytes.size && hexValue(bytes[i + 1]) >= 0 && hexValue(bytes[i + 2]) >= 0) {
            out[length++] = ((hexValue(bytes[i + 1]) shl 4) or hexValue(bytes[i + 2])).toByte()
            i += 3
        } else {
            out[length++] = if (b == '+'.code) ' '.code.toByte() else bytes[i]
            i++
        }
    }
    return out.decodeToString(0, length)
}

private fun hexValue(byte: Byte): Int = when (val c = byte.toInt().toChar()) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

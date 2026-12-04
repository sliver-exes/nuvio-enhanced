package com.nuvio.app.features.p2p

internal data class P2pTorrentFile(
    val index: Int,
    val path: String,
    val size: Long,
)

private val VideoExtensions = setOf("mkv", "mp4", "m4v", "avi", "webm", "mov", "ts", "m2ts", "wmv", "flv", "mpg", "mpeg")

private val SeasonEpisode = Regex("s0*(\\d{1,2})[\\s._-]*e0*(\\d{1,4})", RegexOption.IGNORE_CASE)
private val SeasonXEpisode = Regex("\\b0*(\\d{1,2})x0*(\\d{1,3})\\b", RegexOption.IGNORE_CASE)
private val EpisodeWord = Regex("(?:^|[^a-z])(?:episode|ep|e)[\\s._-]?0*(\\d{1,4})(?:v\\d+)?(?![0-9a-z])", RegexOption.IGNORE_CASE)
/** The "[ABCD1234]" CRC tag many fansub releases end with. */
private val ChecksumTag = Regex("[\\[(][0-9A-Fa-f]{8}[\\])]")
private val WordToken = Regex("[A-Za-z0-9]+")
private val NumberToken = Regex("0*(\\d{1,4})(?:v\\d+)?")

/**
 * Chooses the video to stream or download from a torrent's file list.
 *
 * An explicit [requestedIndex] wins when it exists. Otherwise a file whose name equals [filename]
 * wins, then the only video file. With an [episode] the file named for that episode is taken
 * (the largest when several match) and null is returned when none is, so a season pack never
 * yields the wrong episode. Without an episode the largest video is taken.
 */
internal fun pickP2pTorrentFile(
    files: List<P2pTorrentFile>,
    requestedIndex: Int?,
    filename: String?,
    season: Int?,
    episode: Int?,
): Int? {
    if (requestedIndex != null && files.any { it.index == requestedIndex }) return requestedIndex
    val videos = files.filter { it.isVideo() }
    if (videos.isEmpty()) return null

    val hint = filename?.p2pBaseName()?.takeIf { it.isNotBlank() }
    if (hint != null) {
        videos.filter { it.path.p2pBaseName().equals(hint, ignoreCase = true) }
            .singleOrNull()
            ?.let { return it.index }
    }
    if (videos.size == 1) return videos.single().index
    if (episode == null) return videos.largest().index

    return videos
        .filter { p2pNameMatchesEpisode(it.path.p2pBaseName(), season, episode) }
        .takeIf { it.isNotEmpty() }
        ?.largest()
        ?.index
}

private fun List<P2pTorrentFile>.largest(): P2pTorrentFile = maxByOrNull { it.size } ?: first()

private fun P2pTorrentFile.isVideo(): Boolean =
    path.substringAfterLast('.', "").lowercase() in VideoExtensions

private fun String.p2pBaseName(): String = substringAfterLast('/').substringAfterLast('\\')

/** Whether a release file name is for [episode] (of [season] when the name states one). */
internal fun p2pNameMatchesEpisode(fileName: String, season: Int?, episode: Int): Boolean {
    val name = fileName.substringBeforeLast('.').replace(ChecksumTag, " ")

    (SeasonEpisode.find(name) ?: SeasonXEpisode.find(name))?.let { match ->
        val foundSeason = match.groupValues[1].toInt()
        return match.groupValues[2].toInt() == episode && (season == null || foundSeason == season)
    }
    EpisodeWord.find(name)?.let { return it.groupValues[1].toInt() == episode }

    // Anime releases: "[Group] Show - 05 [1080p]". The episode is the last bare number.
    val lastNumber = WordToken.findAll(name)
        .map { it.value }
        .filter { NumberToken.matches(it) }
        .mapNotNull { NumberToken.matchEntire(it)?.groupValues?.get(1)?.toInt() }
        .filter { it !in 1900..2099 } // a release year
        .lastOrNull()
    return lastNumber == episode
}

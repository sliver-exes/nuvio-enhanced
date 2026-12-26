package com.nuvio.app.features.rclone

/** What a file name says about the title: shared by the index, search and the stream matching that follows. */
internal data class RcloneParsedName(
    val title: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    /** Display badges in a fixed order, for example 2160p, HDR, HEVC, Atmos. */
    val badges: List<String>,
    val group: String?,
) {
    /** Lowercase letters and digits only, single spaces: the key titles are compared by. */
    val normalizedTitle: String get() = RcloneNameParser.normalizeTitle(title)
}

/**
 * Pure, local parsing of release-style file names ("Show.Name.S02E05.2160p.WEB-DL.DDP5.1.Atmos.HDR.HEVC-GROUP.mkv").
 * Nothing here touches the network. Changing the rules means bumping [VERSION] so the index re-parses its rows.
 */
internal object RcloneNameParser {
    const val VERSION = 1

    private val episodePattern = Regex("(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})")
    private val crossPattern = Regex("(?i)\\b(\\d{1,2})x(\\d{2,3})\\b")
    private val animePattern = Regex("\\s-\\s(\\d{1,3})(?:v\\d)?(?:\\s|\\[|\\(|$)")
    private val leadingGroup = Regex("^\\[([^\\]]{1,40})\\]\\s*")
    private val trailingGroup = Regex("-([A-Za-z0-9]{2,15})$")
    private val hCodec = Regex("(?i)\\bh\\.(26[45])")
    private val webDl = Regex("(?i)\\bweb[ ._-]?dl\\b")
    private val token = Regex("[^\\s\\[\\]()_.,+-]+")

    // token (lowercase) -> badge shown, or "" for a marker that only ends the title.
    private val markers: Map<String, String> = mapOf(
        "2160p" to "2160p", "4k" to "2160p", "uhd" to "2160p",
        "1080p" to "1080p", "1080i" to "1080p", "720p" to "720p", "576p" to "576p", "480p" to "480p",
        "hdr" to "HDR", "hdr10" to "HDR", "hdr10plus" to "HDR", "dv" to "DV", "dovi" to "DV",
        "hevc" to "HEVC", "x265" to "HEVC", "h265" to "HEVC", "x264" to "H.264", "h264" to "H.264",
        "avc" to "H.264", "av1" to "AV1", "xvid" to "XviD",
        "atmos" to "Atmos", "truehd" to "TrueHD", "dts" to "DTS", "aac" to "AAC", "ac3" to "AC3",
        "bluray" to "BluRay", "bdrip" to "BluRay", "brrip" to "BluRay", "remux" to "Remux",
        "webdl" to "WEB-DL", "webrip" to "WEBRip", "hdtv" to "HDTV", "dvdrip" to "DVDRip",
        "repack" to "", "proper" to "",
    )

    private val badgeOrder = listOf(
        "2160p", "1080p", "720p", "576p", "480p", "BluRay", "Remux", "WEB-DL", "WEBRip", "HDTV", "DVDRip",
        "HDR", "DV", "HEVC", "H.264", "AV1", "XviD", "Atmos", "TrueHD", "DTS", "DDP", "AAC", "AC3",
    )

    fun parse(fileName: String): RcloneParsedName {
        var stem = stripExtension(fileName).replace('_', ' ').trim()
        var group: String? = null
        leadingGroup.find(stem)?.let {
            group = it.groupValues[1]
            stem = stem.substring(it.value.length)
        }
        stem = hCodec.replace(stem) { "h" + it.groupValues[1] }
        stem = webDl.replace(stem, "WEBDL")
        // Same length as [stem], so positions found in one are valid in the other.
        val spaced = stem.replace('.', ' ')

        var season: Int? = null
        var episode: Int? = null
        var cut = Int.MAX_VALUE
        episodePattern.find(stem)?.let {
            season = it.groupValues[1].toInt()
            episode = it.groupValues[2].toInt()
            cut = minOf(cut, it.range.first)
        } ?: crossPattern.find(stem)?.let {
            season = it.groupValues[1].toInt()
            episode = it.groupValues[2].toInt()
            cut = minOf(cut, it.range.first)
        } ?: animePattern.find(spaced)?.let {
            episode = it.groupValues[1].toInt()
            cut = minOf(cut, it.range.first)
        }

        var year: Int? = null
        var yearStart = -1
        val badges = LinkedHashSet<String>()
        var index = 0
        var markerSeen = false
        for (match in token.findAll(spaced)) {
            val word = match.value.lowercase()
            val start = match.range.first
            // The last year before the first release tag: "Blade Runner 2049 (2017)" is the 2017 film.
            if (!markerSeen && index > 0 && word.length == 4 && word.all { it.isDigit() } && word.toInt() in 1900..2099) {
                year = word.toInt()
                yearStart = start
            }
            if (word.startsWith("ddp") || word == "eac3") {
                markerSeen = true
                badges += "DDP"
                cut = minOf(cut, start)
            } else {
                markers[word]?.let { badge ->
                    markerSeen = true
                    cut = minOf(cut, start)
                    if (badge.isNotEmpty()) badges += badge
                }
            }
            index++
        }
        if (yearStart >= 0) cut = minOf(cut, yearStart)
        if (group == null && markerSeen) group = trailingGroup.find(stem)?.groupValues?.get(1)

        val titleEnd = if (cut == Int.MAX_VALUE) spaced.length else cut
        var title = cleanTitle(spaced.substring(0, titleEnd))
        if (title.isEmpty()) title = cleanTitle(spaced)
        return RcloneParsedName(
            title = title,
            year = year,
            season = season,
            episode = episode,
            badges = badgeOrder.filter { it in badges },
            group = group,
        )
    }

    fun normalizeTitle(title: String): String {
        val out = StringBuilder(title.length)
        var space = false
        for (c in title.lowercase()) {
            if (c.isLetterOrDigit()) {
                if (space && out.isNotEmpty()) out.append(' ')
                space = false
                out.append(c)
            } else {
                space = true
            }
        }
        return out.toString()
    }

    private fun cleanTitle(raw: String): String =
        raw.trim().trim('-', '(', '[', '.', ' ').replace(Regex("\\s+"), " ").trim()

    private fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || name.length - dot > 6) return name
        val ext = name.substring(dot + 1)
        return if (ext.isNotEmpty() && ext.all { it.isLetterOrDigit() }) name.substring(0, dot) else name
    }
}

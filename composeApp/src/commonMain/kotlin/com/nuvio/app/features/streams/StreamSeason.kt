package com.nuvio.app.features.streams

/**
 * Finds the season a release names for itself (S03E01, "Season 3", "S3", "S01-S03") so streams
 * of another season than the one asked for can be set aside. A release with no season in its
 * text (absolute numbering) names none and is never set aside.
 */
internal object StreamSeason {
    private val rangeOfS = Regex("""(?i)\bS(\d{1,2})\s*[-~]\s*S(\d{1,2})\b""")
    private val seasonWord = Regex("""(?i)\bSeasons?\s*(\d{1,2})(?:\s*(?:-|~|to|&|and)\s*(\d{1,2})\b)?""")
    private val ordinalSeason = Regex("""(?i)\b(\d{1,2})(?:st|nd|rd|th)\s+Season\b""")
    private val seasonEpisode = Regex("""(?i)\bS(\d{1,2})\s*[ ._-]?E[Pp]?\d""")
    private val bareSeason = Regex("""(?i)\bS(\d{1,2})\b""")

    fun seasonsIn(text: String): Set<Int> {
        if (text.isBlank()) return emptySet()
        val found = mutableSetOf<Int>()
        fun addRange(first: Int?, last: Int?) {
            if (first == null) return
            val end = last ?: first
            if (end < first || end - first > 40) found += first else for (n in first..end) found += n
        }
        rangeOfS.findAll(text).forEach { addRange(it.groupValues[1].toIntOrNull(), it.groupValues[2].toIntOrNull()) }
        seasonWord.findAll(text).forEach { addRange(it.groupValues[1].toIntOrNull(), it.groupValues[2].toIntOrNull()) }
        ordinalSeason.findAll(text).forEach { addRange(it.groupValues[1].toIntOrNull(), null) }
        seasonEpisode.findAll(text).forEach { addRange(it.groupValues[1].toIntOrNull(), null) }
        bareSeason.findAll(text).forEach { addRange(it.groupValues[1].toIntOrNull(), null) }
        return found
    }

    fun seasonsOf(stream: StreamItem): Set<Int> {
        val found = mutableSetOf<Int>()
        listOf(stream.title, stream.name, stream.description, stream.behaviorHints.filename).forEach { text ->
            if (text != null) found += seasonsIn(text)
        }
        stream.clientResolve?.stream?.raw?.parsed?.seasons?.let { found += it }
        return found
    }

    private val specialNumber = Regex("""(?i)\bSP\d{1,3}\b""")
    private val specialWord = Regex("""(?i)\bOVAs?\b|\bOADs?\b|[\[(]\s*Specials?\s*[\])]|\bSpecials\b""")
    private val packWord = Regex("""(?i)\b(batch|complete|pack|collection)\b|\+""")

    /**
     * True when the release is a special (SPxx, OVA, a Specials tag) and not a pack that merely
     * includes them. Asked for a regular episode, these are not the episode.
     */
    fun isSpecial(stream: StreamItem): Boolean {
        val texts = listOfNotNull(stream.title, stream.name, stream.description, stream.behaviorHints.filename)
        if (texts.any { specialNumber.containsMatchIn(it) }) return true
        return texts.any { specialWord.containsMatchIn(it) } && texts.none { packWord.containsMatchIn(it) }
    }

    /** True when the release names seasons and the requested one is not among them. */
    fun isOtherSeason(stream: StreamItem, requestedSeason: Int?): Boolean {
        if (requestedSeason == null) return false
        if (requestedSeason != 0 && isSpecial(stream)) return true
        val seasons = seasonsOf(stream)
        return seasons.isNotEmpty() && requestedSeason !in seasons
    }

    fun mark(stream: StreamItem, requestedSeason: Int?): StreamItem {
        val other = isOtherSeason(stream, requestedSeason)
        return if (other == stream.otherSeason) stream else stream.copy(otherSeason = other)
    }

    fun mark(group: AddonStreamGroup, requestedSeason: Int?): AddonStreamGroup {
        if (requestedSeason == null || group.streams.isEmpty()) return group
        val marked = group.streams.map { mark(it, requestedSeason) }
        return if (marked.indices.all { marked[it] === group.streams[it] }) group else group.copy(streams = marked)
    }

    fun inSeason(streams: List<StreamItem>, requestedSeason: Int?): List<StreamItem> =
        streams.filterNot { isOtherSeason(it, requestedSeason) }
}

package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry

internal data class ArchiveSubtitleMatch(val entry: ArchiveEntry, val language: String?)

/** Finds the subtitle entries that belong to one video, by name. Pure; the player loads the matches as external tracks. */
internal object ArchiveSubtitleMatcher {
    private val langTail = Regex("""[._\- ]+([A-Za-z]{2,3}|[A-Za-z]{4,12})(?:[._\- ](?:forced|sdh|cc|hi))?$""")

    fun match(video: ArchiveEntry, all: List<ArchiveEntry>): List<ArchiveSubtitleMatch> {
        val subs = all.filter { !it.isDirectory && it.extension in ArchiveJunkRules.subtitleExtensions && it.extension != "idx" }
        if (subs.isEmpty()) return emptyList()
        val vBase = baseOf(video.name)
        val vDir = video.path.substringBeforeLast('/', "")
        val videoCount = all.count { !it.isDirectory && ArchiveJunkRules.classify(it) == ArchiveEntryKind.Video }
        val result = ArrayList<ArchiveSubtitleMatch>()
        for (sub in subs) {
            val sBase = baseOf(sub.name)
            val sDir = sub.path.substringBeforeLast('/', "")
            val sameFolder = sDir == vDir || sDir.startsWith("$vDir/") || vDir.startsWith("$sDir/") || sDir.substringBeforeLast('/', "") == vDir.substringBeforeLast('/', "")
            val underName = sDir.substringAfterLast('/').equals(vBase, true)
            val byName = sBase.equals(vBase, true) || sBase.startsWith(vBase, true) && sBase.length > vBase.length && !sBase[vBase.length].isLetterOrDigit()
            val byEpisode = ArchiveSeasonMapper.episodeKey(video.name)?.let { it == ArchiveSeasonMapper.episodeKey(sub.name) } == true
            val onlyVideo = videoCount == 1 && sameFolder
            if (byName && sameFolder || underName || byEpisode && sameFolder || onlyVideo) {
                val tail = sBase.removePrefix(vBase.takeIf { sBase.startsWith(it, true) } ?: "")
                val lang = (langTail.find(sBase)?.groupValues?.get(1) ?: tail.trim('.', '_', '-', ' ').takeIf { it.isNotEmpty() })
                    ?.takeIf { !it.equals(vBase, true) }
                result += ArchiveSubtitleMatch(sub, lang)
            }
        }
        return result.sortedBy { it.entry.path.lowercase() }
    }

    private fun baseOf(name: String) = name.substringBeforeLast('.', name)
}

/** The next episode inside the same archive, or null at the end or when [current] is not an episode of it. */
internal fun ArchivePickerState.nextEpisodeAfter(currentIndex: Int): ArchiveEntry? {
    val slots = mapping.episodes
    val at = slots.indexOfFirst { it.entry.index == currentIndex }
    if (at < 0) return null
    return slots.getOrNull(at + 1)?.entry
}

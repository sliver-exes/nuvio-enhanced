package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry

internal data class ArchiveSubtitleMatch(val entry: ArchiveEntry, val language: String?)

/** Finds the subtitle entries that belong to one video, by name. Pure; the player loads the matches as external tracks. */
internal object ArchiveSubtitleMatcher {
    private val langTail = Regex("""[._\- ]+([A-Za-z]{2,3}|[A-Za-z]{4,12})(?:[._\- ](?:forced|sdh|cc|hi))?$""")

    fun match(video: ArchiveEntry, all: List<ArchiveEntry>): List<ArchiveSubtitleMatch> {
        val subs = all.filter { !it.isDirectory && isTextSubtitle(it, all) }
        if (subs.isEmpty()) return emptyList()
        val videoKey = ArchiveSeasonMapper.episodeKey(video.name)
        val vBase = baseOf(video.name)
        val vDir = video.path.substringBeforeLast('/', "")
        val videoCount = all.count { !it.isDirectory && ArchiveJunkRules.classify(it) == ArchiveEntryKind.Video }
        val result = ArrayList<ArchiveSubtitleMatch>()
        for (sub in subs) {
            val sBase = baseOf(sub.name)
            val sDir = sub.path.substringBeforeLast('/', "")
            val sameFolder = sDir == vDir || sDir.startsWith("$vDir/") || vDir.startsWith("$sDir/") || sDir.substringBeforeLast('/', "") == vDir.substringBeforeLast('/', "")
            val sFolder = sDir.substringAfterLast('/')
            val underName = sFolder.isNotEmpty() && (sFolder.equals(vBase, true) || sharesLeadingName(sFolder, vBase))
            val byName = sBase.equals(vBase, true) || sBase.startsWith(vBase, true) && sBase.length > vBase.length && !sBase[vBase.length].isLetterOrDigit()
            val byEpisode = videoKey != null && videoKey == ArchiveSeasonMapper.episodeKey(sub.name)
            // "Subs/<episode folder>/2_English.srt": the file name carries no episode, its folder does.
            val byFolderEpisode = videoKey != null && sFolder.isNotEmpty() && videoKey == ArchiveSeasonMapper.episodeKey(sFolder)
            val onlyVideo = videoCount == 1 && sameFolder
            if (byName && sameFolder || underName || byFolderEpisode || byEpisode && sameFolder || onlyVideo) {
                val tail = sBase.removePrefix(vBase.takeIf { sBase.startsWith(it, true) } ?: "")
                val lang = (langTail.find(sBase)?.groupValues?.get(1) ?: tail.trim('.', '_', '-', ' ').takeIf { it.isNotEmpty() })
                    ?.takeIf { !it.equals(vBase, true) }
                result += ArchiveSubtitleMatch(sub, lang)
            }
        }
        return result.sortedBy { it.entry.path.lowercase() }
    }

    private fun baseOf(name: String) = name.substringBeforeLast('.', name)

    /** Folder "Show.S01E02.1080p.WEB" beside a video "Show.S01E02.1080p.WEB-GRP": one name is the other plus a suffix. */
    private fun sharesLeadingName(folder: String, videoBase: String): Boolean {
        val (short, long) = if (folder.length <= videoBase.length) folder to videoBase else videoBase to folder
        return short.length >= 8 && long.startsWith(short, true) && !long[short.length].isLetterOrDigit()
    }

    /**
     * Subtitle entries the player can read as text. PGS (.sup) and VobSub (.idx/.sub pairs) are bitmaps, which the
     * text track loader cannot show; they are left out instead of being decoded as text.
     */
    private fun isTextSubtitle(entry: ArchiveEntry, all: List<ArchiveEntry>): Boolean {
        val ext = entry.extension
        if (ext !in ArchiveJunkRules.subtitleExtensions || ext == "idx" || ext == "sup") return false
        if (ext != "sub") return true
        val base = entry.path.substringBeforeLast('.')
        return all.none { it.extension == "idx" && it.path.substringBeforeLast('.').equals(base, true) }
    }
}

/** The next episode inside the same archive, or null at the end or when [current] is not an episode of it. */
internal fun ArchivePickerState.nextEpisodeAfter(currentIndex: Int): ArchiveEntry? {
    val slots = mapping.episodes
    val at = slots.indexOfFirst { it.entry.index == currentIndex }
    if (at < 0) return null
    return slots.getOrNull(at + 1)?.entry
}

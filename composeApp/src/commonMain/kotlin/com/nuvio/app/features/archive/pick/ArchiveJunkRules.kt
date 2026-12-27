package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry

internal enum class ArchiveEntryKind { Video, Subtitle, Junk, Other, Disc }

/** One tested place that decides what in an archive is worth keeping. */
internal object ArchiveJunkRules {
    val videoExtensions: Set<String> = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mts", "wmv", "flv", "mpg", "mpeg", "ogv", "vob", "3gp",
    )
    val subtitleExtensions: Set<String> = setOf("srt", "ass", "ssa", "sub", "idx", "vtt", "sup")
    private val junkExtensions: Set<String> = setOf(
        "url", "txt", "nfo", "html", "htm", "lnk", "exe", "bat", "sfv", "md5", "diz", "db", "ini", "jpg", "jpeg", "png", "gif", "website",
    )
    private val junkNames = Regex("""(?i)(downloaded\s+from|visit\s+(us|our)|www\.|https?://|torrent|rarbg|yts|ettv|\bads?\b|readme|sample)""")
    private val sampleWord = Regex("""(?i)(^|[^a-z0-9])sample([^a-z0-9]|$)""")
    private val ignoredDirs = setOf("__macosx", "extras", "featurettes", "behind the scenes")

    /** The kind of [entry], looking at its name, folders and size only. */
    fun classify(entry: ArchiveEntry): ArchiveEntryKind = classify(entry.path, entry.uncompressedSize)

    fun classify(path: String, size: Long = -1L): ArchiveEntryKind {
        val name = path.substringAfterLast('/')
        if (name.isEmpty() || name.startsWith("._") || name == ".DS_Store" || name.equals("Thumbs.db", true)) return ArchiveEntryKind.Junk
        val ext = name.substringAfterLast('.', "").lowercase()
        val dirs = path.lowercase().split('/').dropLast(1)
        if (dirs.any { it in ignoredDirs }) return ArchiveEntryKind.Junk
        if (ext in videoExtensions) {
            val sampleDir = dirs.any { it == "sample" || it == "samples" }
            if (sampleDir || sampleWord.containsMatchIn(name.substringBeforeLast('.'))) return ArchiveEntryKind.Junk
            // A tiny "video" next to a real one is an ad clip; a lone small file is still wanted.
            return ArchiveEntryKind.Video
        }
        if (ext == "iso") return ArchiveEntryKind.Disc
        if (ext in subtitleExtensions) return ArchiveEntryKind.Subtitle
        if (ext in junkExtensions) return ArchiveEntryKind.Junk
        if (junkNames.containsMatchIn(name.substringBeforeLast('.'))) return ArchiveEntryKind.Junk
        return ArchiveEntryKind.Other
    }

    fun isKept(kind: ArchiveEntryKind): Boolean = kind == ArchiveEntryKind.Video || kind == ArchiveEntryKind.Subtitle
}

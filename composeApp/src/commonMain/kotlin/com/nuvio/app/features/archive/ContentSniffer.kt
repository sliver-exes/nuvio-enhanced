package com.nuvio.app.features.archive

/** How many leading bytes [sniffContent] looks at. */
internal const val SNIFF_BYTES = 8192

private fun ByteArray.at(index: Int): Int = if (index in indices) this[index].toInt() and 0xFF else -1

private fun ByteArray.startsWith(vararg values: Int, from: Int = 0): Boolean =
    values.indices.all { at(from + it) == values[it] }

private fun ByteArray.ascii(from: Int, text: String): Boolean =
    text.indices.all { at(from + it) == text[it].code }

/** Detects a container by its magic bytes. Names and content types are never consulted. */
internal fun sniffContent(head: ByteArray): ArchiveFormat {
    if (head.size < 4) return ArchiveFormat.Unknown
    return when {
        head.startsWith(0x50, 0x4B, 0x03, 0x04) || head.startsWith(0x50, 0x4B, 0x05, 0x06) -> ArchiveFormat.Zip
        head.startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) -> ArchiveFormat.Rar5
        head.startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) -> ArchiveFormat.Rar4
        head.startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> ArchiveFormat.SevenZip
        head.startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> ArchiveFormat.Xz
        head.startsWith(0x28, 0xB5, 0x2F, 0xFD) -> ArchiveFormat.Zstd
        head.startsWith(0x1F, 0x8B) -> ArchiveFormat.Gzip
        head.ascii(0, "BZh") && head.at(3) in '1'.code..'9'.code -> ArchiveFormat.Bzip2
        head.ascii(257, "ustar") -> ArchiveFormat.Tar
        head.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> ArchiveFormat.Matroska
        listOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp", "sidx", "moof").any { head.ascii(4, it) } ->
            ArchiveFormat.Mp4
        head.size > 188 && head.at(0) == 0x47 && head.at(188) == 0x47 -> ArchiveFormat.MpegTs
        head.ascii(0, "RIFF") && head.ascii(8, "AVI ") -> ArchiveFormat.Avi
        head.ascii(0, "FLV") -> ArchiveFormat.Flv
        head.ascii(0, "OggS") -> ArchiveFormat.Ogg
        else -> ArchiveFormat.Unknown
    }
}

internal val VIDEO_EXTENSIONS: Set<String> = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "wmv", "flv", "mpg", "mpeg", "ogv",
)

internal val ARCHIVE_EXTENSIONS: Set<String> = setOf(
    "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "zst", "bz2", "001",
)

internal fun isVideoFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

/** The path's last segment without query or fragment. */
private fun lastSegment(urlOrName: String): String =
    urlOrName.substringBefore('?').substringBefore('#').substringAfterLast('/')

/**
 * Extension a download of [urlOrName] should be saved with when the name says ".mkv.zip" and the like:
 * the video extension in front of the archive extension. Null when the name has no such pair.
 */
internal fun innerVideoExtensionFromName(urlOrName: String): String? {
    val parts = lastSegment(urlOrName).lowercase().split('.')
    if (parts.size < 3) return null
    val outer = parts[parts.size - 1]
    val inner = parts[parts.size - 2]
    return inner.takeIf { outer in ARCHIVE_EXTENSIONS && it in VIDEO_EXTENSIONS }
}

/** True when the name ends with an archive extension. */
internal fun hasArchiveExtension(urlOrName: String): Boolean =
    lastSegment(urlOrName).substringAfterLast('.', "").lowercase() in ARCHIVE_EXTENSIONS

/**
 * The single video entry of an archive listing, or null when there is none or more than one.
 * Directories and encrypted entries do not count as the video; an encrypted video returns null so
 * it is never streamed as if it were readable.
 */
internal fun singleVideoEntry(entries: List<ArchiveEntry>): ArchiveEntry? {
    val videos = entries.filter { !it.isDirectory && isVideoFileName(it.name) }
    return videos.singleOrNull()?.takeIf { !it.isEncrypted }
}

/**
 * File name for the saved video: [savedName] with a trailing archive extension replaced by the
 * extension of the inner video [entryName] ("Show_ab1.zip" + "Show.mkv" gives "Show_ab1.mkv").
 * A name that already ends in the video's extension is unchanged.
 */
internal fun nameForInnerVideo(savedName: String, entryName: String): String {
    val entryExt = entryName.substringAfterLast('.', "").lowercase().takeIf { it in VIDEO_EXTENSIONS } ?: return savedName
    val ext = savedName.substringAfterLast('.', "").lowercase()
    val base = savedName.substringBeforeLast('.', savedName)
    return when {
        ext == entryExt -> savedName
        ext in ARCHIVE_EXTENSIONS -> "$base.$entryExt"
        else -> savedName
    }
}

/**
 * Name for a video unpacked next to its archive [archiveName]: the archive name with the video's extension, and
 * never the archive's own name or one [taken] already ("Show.zip" gives "Show.mkv", then "Show (2).mkv"). A saved
 * name without an archive extension ("Movie.2020") or already ending in the video's extension ("x.mkv" holding a
 * zip) used to come back unchanged, so the unpacked video replaced the archive it was read from.
 */
internal fun uniqueExtractedName(archiveName: String, entryName: String, taken: (String) -> Boolean): String {
    val entryExt = entryName.substringAfterLast('.', "").lowercase().takeIf { it in VIDEO_EXTENSIONS } ?: "mkv"
    val ext = archiveName.substringAfterLast('.', "").lowercase()
    val base = if (ext in ARCHIVE_EXTENSIONS || ext == entryExt) archiveName.substringBeforeLast('.') else archiveName
    var candidate = "$base.$entryExt"
    var count = 2
    while (candidate.equals(archiveName, ignoreCase = true) || taken(candidate)) {
        candidate = "$base ($count).$entryExt"
        count++
    }
    return candidate
}

/** True when the URL's path ends in an archive extension (zip, rar, 7z, tar...): worth a peek inside. */
internal fun isArchiveUrl(url: String): Boolean = hasArchiveExtension(url)

/** True when the URL's path ends in ".zip": the one hint that makes a download peek inside before fetching. */
internal fun isZipUrl(url: String): Boolean =
    lastSegment(url).substringAfterLast('.', "").lowercase() == "zip"

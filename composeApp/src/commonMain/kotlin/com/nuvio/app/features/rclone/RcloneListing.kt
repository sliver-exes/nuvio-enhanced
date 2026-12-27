package com.nuvio.app.features.rclone

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal data class RcloneVideo(val name: String, val size: Long)

/** Any file of a live listing, kept for the write-through into the index; [modTimeMs] is 0 when the backend gave none. */
internal data class RcloneFile(val name: String, val size: Long, val modTimeMs: Long = 0L)

/**
 * One folder, already reduced to what the browser shows: sub-folders and video files, plus the names of subtitle
 * files that sit beside them (kept for sidecar matching, never listed). Everything is sorted.
 */
internal class RcloneFolder(
    val folders: List<String>,
    val videos: List<RcloneVideo>,
    val subtitles: List<String>,
    /** Artwork beside the videos (poster.jpg, "Movie-poster.jpg" and the like), kept for sidecar art. */
    val images: List<String> = emptyList(),
    /** Kodi / Jellyfin .nfo files, kept for sidecar info. */
    val nfos: List<String> = emptyList(),
    /** Every file of the folder with its time, for the write-through; null for a listing read from an older cache file. */
    val files: List<RcloneFile>? = null,
) {
    val isEmpty: Boolean get() = folders.isEmpty() && videos.isEmpty()
    val rowCount: Int get() = folders.size + videos.size
}

@Serializable
private data class RawList(@SerialName("list") val list: List<RawEntry> = emptyList())

@Serializable
private data class RawEntry(
    @SerialName("Name") val name: String = "",
    @SerialName("Size") val size: Long = -1,
    @SerialName("IsDir") val isDir: Boolean = false,
    @SerialName("ModTime") val modTime: String = "",
)

/** Turns one `operations/list` answer into a [RcloneFolder]. Pure, so it is unit-tested. */
internal object RcloneListing {
    val VIDEO_EXTENSIONS: Set<String> = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts")
    val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "ass", "ssa", "vtt")

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * `operations/list` for one folder, never recursive, without MIME types (they cost the backend extra work and
     * are not shown). Modification times are asked for, as the index run does, unless [noModTime] (a backend where reading them costs a call per file, see [RcloneFeatures.skipModTime]). The remote part is the folder path inside [remote].
     */
    fun request(remote: String, path: String, noModTime: Boolean = false): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", false)
            if (noModTime) put("noModTime", true)
            put("noMimeType", true)
        }
        // A backend that does not answer ends the call by itself (the UI also gives up, see RcloneLibrary.LIST_TIMEOUT_MS).
        putJsonObject("_config") {
            put("ConnectTimeout", "15s")
            put("Timeout", "30s")
            put("LowLevelRetries", 1)
        }
    }.toString()

    fun parse(output: String): RcloneFolder {
        val entries = json.decodeFromString<RawList>(output).list
        val folders = ArrayList<String>()
        val videos = ArrayList<RcloneVideo>()
        val subtitles = ArrayList<String>()
        val images = ArrayList<String>()
        val nfos = ArrayList<String>()
        val files = ArrayList<RcloneFile>()
        for (entry in entries) {
            if (entry.name.isEmpty()) continue
            if (entry.isDir) {
                folders += entry.name
                continue
            }
            files += RcloneFile(entry.name, entry.size, RcloneIndexListing.parseModTime(entry.modTime))
            when (extension(entry.name)) {
                in VIDEO_EXTENSIONS -> videos += RcloneVideo(entry.name, entry.size)
                in SUBTITLE_EXTENSIONS -> subtitles += entry.name
                in RcloneSidecars.IMAGE_EXTENSIONS -> images += entry.name
                "nfo" -> nfos += entry.name
            }
        }
        // A huge folder can hold thousands of images; only the ones that can be art for a video here are kept.
        val videoBases = videos.map { it.name.substringBeforeLast('.').lowercase() }.toSet()
        return RcloneFolder(
            // A union or alias remote can report a name twice; the lists use names as keys.
            folders = folders.distinct().sortedWith(naturalOrder),
            videos = videos.distinctBy { it.name }.sortedWith(compareBy(naturalOrder) { it.name }),
            subtitles = subtitles.distinct().sortedWith(naturalOrder),
            images = images.filter { RcloneSidecars.isArtName(it, videoBases) }.distinct().sortedWith(naturalOrder),
            nfos = nfos.filter { RcloneSidecars.isInfoName(it, videoBases) }.distinct().sortedWith(naturalOrder),
            files = files.distinctBy { it.name },
        )
    }

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    fun isVideo(name: String): Boolean = extension(name) in VIDEO_EXTENSIONS

    /** Case-insensitive, with runs of digits compared as numbers ("ep2" before "ep10"). */
    val naturalOrder: Comparator<String> = Comparator { a, b -> naturalCompare(a, b) }

    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val da = a.substring(i, ei).trimStart('0')
                val db = b.substring(j, ej).trimStart('0')
                if (da.length != db.length) return da.length - db.length
                val byDigits = da.compareTo(db)
                if (byDigits != 0) return byDigits
                i = ei
                j = ej
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++
                j++
            }
        }
        val byLength = (a.length - i) - (b.length - j)
        return if (byLength != 0) byLength else a.compareTo(b)
    }
}

/** "1.4 GB" style size. Rounds to one decimal place and never prints a negative or unknown size. */
internal fun formatRcloneSize(bytes: Long): String {
    if (bytes < 0) return ""
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    if (unit == 0) return "$bytes B"
    val tenths = (value * 10 + 0.5).toLong()
    return "${tenths / 10}.${tenths % 10} ${units[unit]}"
}

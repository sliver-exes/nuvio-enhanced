package com.nuvio.app.features.rclone

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Serializable
private data class IndexRawList(@SerialName("list") val list: List<IndexRawEntry> = emptyList())

@Serializable
private data class IndexRawEntry(
    @SerialName("Path") val path: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Size") val size: Long = -1,
    @SerialName("ModTime") val modTime: String = "",
    @SerialName("IsDir") val isDir: Boolean = false,
)

@Serializable
private data class IndexRawFsInfo(@SerialName("Features") val features: Map<String, JsonElement> = emptyMap())

/** The index's two kinds of operations/list call, and how their answers become [IndexEntry] rows. Pure; unit-tested. */
internal object RcloneIndexListing {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * One folder, one level, with modification times: files and the folders to visit next. [path] is inside [remote].
     */
    fun levelRequest(remote: String, path: String): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", false)
            put("noMimeType", true)
        }
    }.toString()

    /** Everything below [path], files only: rclone walks it with ListR where the backend has it. */
    fun treeRequest(remote: String, path: String): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", true)
            put("filesOnly", true)
            put("noMimeType", true)
        }
    }.toString()

    fun fsInfoRequest(remote: String): String = buildJsonObject { put("fs", "$remote:") }.toString()

    /** operations/fsinfo: Features.ListR. Anything unreadable counts as "not supported", which is the safe walk. */
    fun supportsListR(output: String): Boolean = try {
        val value = json.decodeFromString<IndexRawFsInfo>(output).features["ListR"]
        (value as? JsonPrimitive)?.content == "true"
    } catch (e: Exception) {
        false
    }

    /**
     * [base] is the folder that was listed; rclone reports names relative to it. Files that are neither video nor
     * subtitle are dropped here, so they never reach the database. [folders] are returned as full paths.
     */
    fun parse(output: String, base: String): IndexPage {
        val raw = json.decodeFromString<IndexRawList>(output).list
        val entries = ArrayList<IndexEntry>()
        val folders = ArrayList<String>()
        for (item in raw) {
            val relative = item.path.ifEmpty { item.name }
            if (relative.isEmpty()) continue
            val full = RclonePaths.join(base, relative)
            if (item.isDir) {
                folders += full
                continue
            }
            val name = item.name.ifEmpty { RclonePaths.name(relative) }
            val extension = RcloneListing.extension(name)
            val modified = parseModTime(item.modTime)
            when (extension) {
                in RcloneListing.VIDEO_EXTENSIONS -> {
                    val parsed = RcloneNameParser.parse(name)
                    entries += IndexEntry(
                        path = full,
                        name = name,
                        size = item.size,
                        modTimeMs = modified,
                        kind = INDEX_KIND_VIDEO,
                        title = parsed.title,
                        year = parsed.year,
                        season = parsed.season,
                        episode = parsed.episode,
                        badges = parsed.badges.joinToString(","),
                        group = parsed.group,
                    )
                }
                in RcloneListing.SUBTITLE_EXTENSIONS ->
                    entries += IndexEntry(full, name, item.size, modified, INDEX_KIND_SUBTITLE)
            }
        }
        return IndexPage(entries, folders.distinct())
    }

    /** "2024-03-09T21:14:05.123456789Z" or with a "+05:30" offset to epoch milliseconds; 0 when unreadable. */
    fun parseModTime(text: String): Long {
        if (text.length < 19) return 0
        return try {
            val year = text.substring(0, 4).toInt()
            val month = text.substring(5, 7).toInt()
            val day = text.substring(8, 10).toInt()
            val hour = text.substring(11, 13).toInt()
            val minute = text.substring(14, 16).toInt()
            val second = text.substring(17, 19).toInt()
            var index = 19
            var millis = 0L
            if (index < text.length && text[index] == '.') {
                index++
                val start = index
                while (index < text.length && text[index].isDigit()) index++
                millis = text.substring(start, index).padEnd(3, '0').substring(0, 3).toLong()
            }
            var offsetSeconds = 0L
            if (index < text.length && (text[index] == '+' || text[index] == '-')) {
                val sign = if (text[index] == '-') -1 else 1
                val hours = text.substring(index + 1, index + 3).toInt()
                val minutes = text.substring(index + 4, index + 6).toInt()
                offsetSeconds = sign * (hours * 3600L + minutes * 60L)
            }
            val days = daysFromCivil(year, month, day)
            ((days * 86400L + hour * 3600L + minute * 60L + second - offsetSeconds) * 1000L) + millis
        } catch (e: RuntimeException) {
            0
        }
    }

    // Howard Hinnant's days_from_civil: days since 1970-01-01 of a proleptic Gregorian date.
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }
}

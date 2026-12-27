package com.nuvio.app.features.rclone

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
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

/** The index's two kinds of operations/list call, and how their answers become [IndexEntry] rows. Pure; unit-tested. */
internal object RcloneIndexListing {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * One folder, one level, with modification times: files and the folders to visit next. [path] is inside [remote].
     */
    fun levelRequest(remote: String, path: String, noModTime: Boolean = false): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", false)
            if (noModTime) put("noModTime", true)
            put("noMimeType", true)
        }
        putJsonObject("_config") { putBackendLimits() }
    }.toString()

    /**
     * A slice: [path] and [depth] levels below it, files and folders. rclone's own depth limit does the cut: the
     * per-call `_config` block takes `MaxDepth` (ListJSON reads it through ConfigMaxDepth, fs/operations/lsjson.go:249),
     * so the answer stays bounded however big the tree is. The folders at the cut are the ones to visit next.
     * Note rclone drops ListR for a bounded walk (fs/walk/walk.go:157, "maxLevel >= 0"), so a slice costs one
     * backend list per folder, the same as the breadth-first walk, but in one bridge call.
     */
    fun sliceRequest(remote: String, path: String, depth: Int, noModTime: Boolean = false): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", true)
            if (noModTime) put("noModTime", true)
            put("noMimeType", true)
        }
        putJsonObject("_config") {
            put("MaxDepth", depth)
            putBackendLimits()
        }
    }.toString()

    // The same limits as RcloneListing.request: a backend that does not answer ends the call itself, with few retries,
    // instead of working through rclone's own (longer) defaults inside the CALL_TIMEOUT_MS window.
    private fun kotlinx.serialization.json.JsonObjectBuilder.putBackendLimits() {
        put("ConnectTimeout", "15s")
        put("Timeout", "30s")
        put("LowLevelRetries", 1)
    }

    /** One list call of the index gives up after this; the run of that remote stops and the next remote goes on. */
    const val CALL_TIMEOUT_MS = 120_000L

    /** job/status poll gaps of an index list call (a browse uses 20 to 200 ms): the index polls a little slower. job/status is a bookkeeping call, not a backend transaction. */
    const val POLL_MIN_MS = 100L
    const val POLL_MAX_MS = 500L

    /** List calls of one run in flight at once: one, so the index is a trickle (see [IndexLane]). */
    const val CONCURRENCY = 1

    /** Depth of a whole-subtree listing: no level is a cut. */
    const val SUBTREE_DEPTH = Int.MAX_VALUE

    /** A whole subtree is a bigger answer than a slice and takes longer; its deadline is longer too. */
    const val SUBTREE_TIMEOUT_MS = 300_000L

    /**
     * A recursive listing of [path] with no depth limit. rclone then lists it with the backend's own recursive call when
     * it has one (ListR): ListJSON walks with walk.ListR and ConfigMaxDepth -1 (fs/operations/lsjson.go:249), and
     * walk.ListR uses the backend's ListR whenever it exists and the depth is unbounded (fs/walk/walk.go:149-163);
     * `--fast-list` (UseListR) only matters to walk.Walk (walk.go:73), so it is not sent. Backends without ListR
     * would walk folder by folder inside the one call, so the indexer uses this only where operations/fsinfo says ListR.
     */
    fun subtreeRequest(remote: String, path: String, noModTime: Boolean = false): String = buildJsonObject {
        put("fs", "$remote:")
        put("remote", path)
        putJsonObject("opt") {
            put("recurse", true)
            if (noModTime) put("noModTime", true)
            put("noMimeType", true)
        }
        putJsonObject("_config") { putBackendLimits() }
    }.toString()

    /** Levels one slice call reaches below its folder. */
    const val SLICE_DEPTH = 2

    /**
     * An answer longer than this is not parsed. Measured on the JVM in CI (run 51961807547, RcloneIndexMeasureTest):
     * one lsjson entry with a 75-character name is 262 characters, 2.6 million characters per 10k entries, and the
     * parsed rows stay about 5.5 MB per 10k entries. Android keeps strings in UTF-16, so the text alone is twice
     * that there (an estimate, not measured on a device). 10 million characters is about 38k such entries: well
     * past any normal folder, and a few tens of MB while parsed.
     */
    const val MAX_JSON_CHARS = 10_000_000

    /** A listing with more raw entries than this is too wide to slice below: its folders are walked one level at a time. */
    const val WIDE_PAGE = 2000

    /**
     * operations/list reports Path from the root of the fs, not from the listed folder: listing remote "pb-drop" of
     * fs "Nuvio:" answers "pb-drop/Movies", not "Movies" (measured on rclone v1.76.0, local, memory and combine
     * remotes alike). Below the root the folder's own path is cut off so everything else sees names inside it.
     */
    internal fun relativeTo(base: String, path: String): String =
        if (base.isNotEmpty() && path.startsWith("$base/")) path.substring(base.length + 1) else path

    /**
     * [base] is the folder that was listed; [item]s are named from it (see [relativeTo]). Every file is kept: videos and
     * subtitles with what their name says, any other file as [INDEX_KIND_OTHER] (name, size, time). [folders] are
     * returned as full paths. For a slice of [depth] levels only the folders at the cut (exactly [depth] levels down)
     * come back: the ones above it are already inside the answer, and are returned as [IndexPage.listed]. A whole
     * subtree ([SUBTREE_DEPTH]) has no cut: every folder in it is listed.
     */
    fun parse(output: String, base: String, depth: Int = 1): IndexPage {
        val raw = json.decodeFromString<IndexRawList>(output).list
        val entries = ArrayList<IndexEntry>()
        val folders = ArrayList<String>()
        val listed = ArrayList<String>()
        for (item in raw) {
            val relative = relativeTo(base, item.path.ifEmpty { item.name })
            if (relative.isEmpty()) continue
            val full = RclonePaths.join(base, relative)
            if (item.isDir) {
                val level = relative.count { it == '/' } + 1
                if (level == depth) folders += full else if (level < depth) listed += full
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
                else -> entries += IndexEntry(full, name, item.size, modified, INDEX_KIND_OTHER)
            }
        }
        return IndexPage(entries, folders.distinct(), raw.size, listed = listed.distinct())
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

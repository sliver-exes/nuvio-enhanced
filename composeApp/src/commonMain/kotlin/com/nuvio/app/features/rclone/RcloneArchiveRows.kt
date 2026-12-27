package com.nuvio.app.features.rclone

import com.nuvio.app.features.archive.ARCHIVE_EXTENSIONS
import com.nuvio.app.features.archive.hasArchiveExtension

/**
 * Archives (.zip, .rar, .7z, .tar, .001 and the like) are rows in the cloud folder browse, beside the videos, and open
 * through the same archive flow as an addon stream with such a link. Search and Titles stay video-only.
 * Only the first part of a multi-part set is a row: "x.part2.rar" and later are read through the first one.
 */
internal object RcloneArchiveRows {
    private val laterPart = Regex("""\.part0*([2-9]|[1-9]\d+)\.rar$""", RegexOption.IGNORE_CASE)

    fun isArchive(name: String): Boolean = hasArchiveExtension(name) && !laterPart.containsMatchIn(name)

    /** SQL for the files of a folder that browse shows: videos, and the archives the indexer stored as other files. */
    fun browseKindSql(column: String = "f"): String {
        val lowered = "lower($column.name)"
        val extensions = ARCHIVE_EXTENSIONS.sorted().joinToString(" OR ") { "$lowered LIKE '%.$it'" }
        val later = "$lowered LIKE '%.part%.rar' AND $lowered NOT LIKE '%.part1.rar' AND " +
            "$lowered NOT LIKE '%.part01.rar' AND $lowered NOT LIKE '%.part001.rar'"
        return "($column.kind = $INDEX_KIND_VIDEO OR ($column.kind = $INDEX_KIND_OTHER AND ($extensions) AND NOT ($later)))"
    }
}

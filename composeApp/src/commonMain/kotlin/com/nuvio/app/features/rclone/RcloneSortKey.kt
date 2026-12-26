package com.nuvio.app.features.rclone

/**
 * The natural A to Z order of names as a plain string, so SQLite can sort and page by it (ORDER BY key LIMIT/OFFSET
 * compares UTF-8 bytes): lower case, and every run of ASCII digits as a number, zero-padded to [DIGIT_WIDTH] places
 * ("2" before "10"). Names that differ only in case or leading zeros get the same key; the caller adds the name as
 * the tie-break. A digit run longer than [DIGIT_WIDTH] places is kept as it is (past any real file name).
 *
 * The key is made character by character, so the key of "a/b" is key("a") + "/" + key("b"): the folder queries
 * rely on it to cut a child's key out of a descendant's path key.
 */
internal object RcloneSortKey {
    const val DIGIT_WIDTH = 20

    fun of(name: String): String {
        val out = StringBuilder(name.length + 8)
        var i = 0
        while (i < name.length) {
            val c = name[i]
            if (c in '0'..'9') {
                var end = i
                while (end < name.length && name[end] in '0'..'9') end++
                val digits = name.substring(i, end).trimStart('0').ifEmpty { "0" }
                repeat(DIGIT_WIDTH - digits.length) { out.append('0') }
                out.append(digits)
                i = end
            } else {
                out.append(c.lowercaseChar())
                i++
            }
        }
        return out.toString()
    }

    /** Rows per backfill transaction. */
    const val BATCH = 2000

    /**
     * Fills the sort key of every row that has none, [BATCH] rows per call of [table], walking the ids upward so
     * each batch reads only new rows. Idempotent: a finished table does nothing, an interrupted one resumes.
     * Returns the number of rows filled.
     */
    fun backfill(table: SortKeyTable): Int {
        var after = 0L
        var filled = 0
        while (true) {
            val rows = table.missing(after, BATCH)
            if (rows.isEmpty()) return filled
            table.assign(rows.map { (id, text) -> id to of(text) })
            after = rows.last().first
            filled += rows.size
        }
    }
}

/** One table whose rows carry a sort key: the rows still without one, and the write of the keys. */
internal interface SortKeyTable {
    /** Up to [limit] rows (id, text to key) with an empty key and an id above [afterId], by ascending id. */
    fun missing(afterId: Long, limit: Int): List<Pair<Long, String>>

    /** Stores the keys (id, key), in one transaction. */
    fun assign(keys: List<Pair<Long, String>>)
}

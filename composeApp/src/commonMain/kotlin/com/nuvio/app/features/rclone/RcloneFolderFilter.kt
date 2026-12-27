package com.nuvio.app.features.rclone

/**
 * The "Filter this folder" box of Discover > Cloud, like the filter box on rclone serve's listing page. Pure parts:
 * the in-memory matcher (live folders, whose listing is already cached), and the pieces of the SQL one (indexed
 * folders, which are paged, so the filter has to be in the query to be right across pages).
 */
internal object RcloneFolderFilter {
    /** Letters with their accented forms: the first one is what the rest fold to. */
    private val accentGroups = listOf(
        "aàáâãäåāăą", "cçćč", "dďđ", "eèéêëēėęě", "iìíîïīį", "lł", "nñńň", "oòóôõöøōő", "uùúûüūůűų", "yýÿ", "zžźż", "sšśş",
    )
    private val accents: Map<Char, Char> = buildMap {
        accentGroups.forEach { group -> group.drop(1).forEach { put(it, group[0]) } }
    }

    /** Lower case, accents gone, and only letters and digits left: "A.C.O.D." and "Café-Society" become "acod" and "cafesociety". */
    fun fold(text: String): String = buildString {
        for (raw in text) {
            val c = raw.lowercaseChar().let { accents[it] ?: it }
            if (c.isLetterOrDigit()) append(c)
        }
    }

    /** True when [query] is empty or its folded form is inside the folded [name]. */
    fun matches(name: String, query: String): Boolean {
        val needle = fold(query)
        return needle.isEmpty() || fold(name).contains(needle)
    }

    /** The folder view narrowed to the rows whose name matches. Order is kept (it is already natural A to Z). */
    fun apply(view: CloudFolderView, query: String): CloudFolderView {
        if (fold(query).isEmpty()) return view
        return CloudFolderView(
            folders = view.folders.filter { matches(it, query) },
            videos = view.videos.filter { matches(it.name, query) },
            hasMore = false,
            liveFrom = view.liveFrom,
            savedFrom = view.savedFrom,
        )
    }

    /** What the filter counts as one entry of the folder: its sub-folders plus its videos. */
    fun size(view: CloudFolderView): Int = view.folders.size + view.videos.size

    // ---- SQL -------------------------------------------------------------------------------------------------

    /** Characters the SQL comparison ignores in names (and so in the query): the usual separators of release names. */
    private const val SQL_STRIPPED = ". _-'"

    /** The query as the SQL compares it: lower case, separators removed. */
    fun sqlKey(query: String): String = query.lowercase().filter { it !in SQL_STRIPPED }

    /** The same on a name, for the tests and for the stores that filter in memory. */
    fun sqlKeyOfName(name: String): String = sqlKey(name)

    /** True when the SQL comparison would match: the name's key contains the query's key. */
    fun sqlMatches(name: String, key: String): Boolean = key.isEmpty() || sqlKeyOfName(name).contains(key)

    /** [key] as a LIKE pattern with `\` as the escape character: `%`, `_` and `\` in the text match themselves. */
    fun likePattern(key: String): String = "%" + escapeLike(key) + "%"

    fun escapeLike(text: String): String = buildString {
        for (c in text) {
            if (c == '\\' || c == '%' || c == '_') append('\\')
            append(c)
        }
    }

    /** SQL for [column] with lower case applied and the stripped separators removed, to compare with [likePattern]. */
    fun sqlName(column: String): String {
        var expr = "lower($column)"
        for (c in SQL_STRIPPED) expr = "replace($expr,'${if (c == '\'') "''" else c.toString()}','')"
        return expr
    }
}

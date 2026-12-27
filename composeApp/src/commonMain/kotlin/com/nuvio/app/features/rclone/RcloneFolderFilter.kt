package com.nuvio.app.features.rclone

/**
 * The "Filter this folder" box of Discover > Cloud, like the filter box on rclone serve's listing page: an in-memory
 * matcher. A live folder's listing is cached; an indexed folder's whole child list is read once when a filter is typed,
 * so the result is right across pages.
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
}

package com.nuvio.app.features.rclone

/** An id spelled in a folder or file name: "{imdb-tt0133093}", "[tmdbid-603]", "tt0133093", "[anidb-21]". */
internal class CloudNameId(val source: String, val value: String)

/** Pure matching helpers for [RcloneCloudMeta]; unit-tested. */
internal object RcloneCloudMatch {
    private val tagged = Regex("(?i)[\\[{(]\\s*(imdb|imdbid|tmdb|tmdbid|anidb|anidbid)[ ._=-]*([a-z]{0,2}\\d+)\\s*[\\]})]")
    private val bareImdb = Regex("(?i)\\b(tt\\d{7,9})\\b")

    /** The first id found in [name] (an id in the name beats any lookup); null when none. */
    fun idInName(name: String): CloudNameId? {
        for (match in tagged.findAll(name)) {
            val kind = match.groupValues[1].lowercase().removeSuffix("id")
            val value = match.groupValues[2].lowercase()
            when (kind) {
                "imdb" -> if (Regex("tt\\d{7,9}").matches(value)) return CloudNameId("imdb", value)
                "tmdb", "anidb" -> if (value.all { it.isDigit() }) return CloudNameId(kind, value)
            }
        }
        bareImdb.find(name)?.let { return CloudNameId("imdb", it.groupValues[1].lowercase()) }
        return null
    }

    /**
     * The id a card's own names spell: its file or folder name first, then (for a film) the folder it sits in. Null when
     * none of them carries one.
     */
    fun idOfCard(card: CloudCard): CloudNameId? {
        val names = when (card.kind) {
            CloudCardKind.Movie -> listOf(RclonePaths.name(card.path), RclonePaths.name(RclonePaths.parent(card.path)))
            CloudCardKind.Series -> {
                val folderCard = RcloneItemRef.parse(card.id)?.let { RclonePlaylistRefs.parse(it) } is RclonePlaylistRef.Folder
                if (folderCard) listOf(RclonePaths.name(card.path))
                else listOfNotNull(RcloneLookupNames.seriesFolder(card.path), RclonePaths.name(card.path))
            }
            CloudCardKind.Folder -> emptyList()
        }
        return names.firstNotNullOfOrNull { idInName(it) }
    }

    /**
     * The file the online lookup is anchored on: Movie card = its file; Series card = its first episode (a series folder is
     * named by [RcloneLookupNames.query] through that episode's folders); Folder = null (no lookup).
     */
    fun anchor(card: CloudCard): IndexHit? = card.anchor
}

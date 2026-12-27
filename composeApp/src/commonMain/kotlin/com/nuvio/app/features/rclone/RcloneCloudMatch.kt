package com.nuvio.app.features.rclone

/** An id spelled in a folder or file name: "{imdb-tt0133093}", "[tmdbid-603]", "tt0133093", "[anidb-21]". */
internal class CloudNameId(val source: String, val value: String)

/** Pure matching helpers for [RcloneCloudMeta]; unit-tested. */
internal object RcloneCloudMatch {
    /** The first id found in [name] (an id in the name beats any lookup); null when none. */
    fun idInName(name: String): CloudNameId? {
        TODO("step 2")
    }

    /**
     * The file and name the online lookup is anchored on, and the media hint: Movie card = its file; Series card =
     * its first episode (folder name wins for a series folder, via [RcloneLookupNames.query]); Folder = null (no lookup).
     */
    fun anchor(card: CloudCard): IndexHit? = card.anchor
}

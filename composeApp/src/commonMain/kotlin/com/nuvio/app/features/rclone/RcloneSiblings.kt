package com.nuvio.app.features.rclone

import com.nuvio.app.features.home.MetaPreview

/**
 * A video opened from a cloud folder listing plays on through its siblings: the files that sit next to it, in natural
 * number order (1, 2, 3, 10, 11, 12, not 1, 10, 11, 2), so the player's next-episode logic advances to the next file.
 * The opened title is a folder playlist ([RclonePlaylistRef.Folder] with `flat`) whose page starts on the tapped file.
 * Pure apart from [RcloneBrowsePrefs] being passed in by the caller.
 */
internal object RcloneSiblings {
    /** The videos of [hits] in the order the playlist plays them: natural order of the path. */
    fun ordered(hits: Collection<IndexHit>): List<IndexHit> =
        hits.filter { RcloneListing.isVideo(it.name) }.distinctBy { it.path }.sortedWith(compareBy(RcloneListing.naturalOrder) { it.path })

    /**
     * Whether the files of one folder are a set that is watched in turn (lectures, a series, a numbered collection) and
     * not a shelf of unrelated films: two or more videos, of which fewer than half look like a film with a year
     * ("Alpha (2001).mkv"). A films folder keeps opening each file as its own title page, with its own metadata.
     */
    fun isSet(siblings: List<IndexHit>): Boolean {
        if (siblings.size < 2) return false
        val films = siblings.count { it.year != null && it.episode == null }
        return films * 2 < siblings.size
    }

    /**
     * What tapping [hit] opens: [base] (what the file opened before) unless the file is one of a set, then the folder
     * playlist focused on it. [siblings] are the videos of the open folder listing, [hit] among them.
     */
    fun preview(hit: IndexHit, siblings: Collection<IndexHit>, base: MetaPreview): MetaPreview {
        if (base.type != "movie") return base // an episode of a series already opens its whole series
        val list = ordered(siblings)
        if (!isSet(list)) return base
        val index = list.indexOfFirst { it.path == hit.path }
        if (index < 0) return base
        val folder = RclonePaths.parent(hit.path)
        return MetaPreview(
            id = RclonePlaylistRefs.folderRef(hit.remote, folder, null, focus = 1 to index + 1, flat = true).encode(),
            type = "series",
            name = RclonePaths.name(folder).ifEmpty { hit.remote },
        )
    }

    /** The videos directly in [folder], read through [children] (the index's folder listing); at most [limit]. */
    suspend fun direct(folder: String, limit: Int, children: suspend (String) -> IndexChildren): List<IndexHit> =
        children(folder).videos.take(limit)
}

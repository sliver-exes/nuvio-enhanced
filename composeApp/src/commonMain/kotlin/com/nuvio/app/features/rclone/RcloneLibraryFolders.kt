package com.nuvio.app.features.rclone

import com.nuvio.app.features.search.SearchRepository

/** Where a folder saved in the Library opens in Discover > Cloud: the catalogue, its scope (null: every remote) and the path in it. */
internal class LibraryFolderTarget(val catalogKey: String, val scope: String?, val path: String)

/**
 * A cloud folder saved in the Library ("Add to library" on a folder) opens as a folder to browse: Discover > Cloud at
 * that folder, not a title page. Android and iOS share it (commonMain).
 */
internal object RcloneLibraryFolders {
    /** Pure: where the Library item [id] opens, given the active remotes; null when [id] is not a saved cloud folder. */
    fun target(id: String, active: List<String>): LibraryFolderTarget? {
        val (remote, folder) = RcloneCloudIds.parseFolder(id) ?: return null
        val key = RcloneDiscover.catalogKeyFor(remote, active)
        val scope = RcloneDiscover.remoteOf(key)
        return LibraryFolderTarget(key, scope, CloudSearchScoping.discoverPath(scope, remote, folder))
    }

    /**
     * Opens the folder behind the Library item [id] and returns true; false when [id] is not a saved cloud folder.
     * [showSearchTab] brings Discover (the Search tab) to the front.
     */
    fun open(id: String, showSearchTab: () -> Unit): Boolean {
        val target = target(id, RcloneLibrary.activeRemotes.value) ?: return false
        RcloneDiscover.openFolder(target)
        SearchRepository.showCloudCatalog(target.catalogKey)
        showSearchTab()
        return true
    }
}

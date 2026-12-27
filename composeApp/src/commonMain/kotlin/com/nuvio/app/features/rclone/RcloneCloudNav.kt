package com.nuvio.app.features.rclone

import com.nuvio.app.features.search.SearchRepository

/** Opens the cloud browser (Discover, Type Cloud) at a folder, for a Folder card tapped in the library. */
internal object RcloneCloudNav {
    /** Picks the remote's own catalogue (else All active, where the path starts with the remote) and goes to the folder. */
    fun openFolder(remote: String, folder: String) {
        val active = RcloneLibrary.activeRemotes.value
        SearchRepository.selectDiscoverType(RCLONE_DISCOVER_TYPE)
        SearchRepository.selectDiscoverCatalog("cloud:$remote")
        val key = SearchRepository.discoverUiState.value.selectedCatalogKey
        val scope = if (key?.startsWith("cloud:") == true) RcloneDiscover.remoteOf(key)?.takeIf { it in active } else null
        RcloneDiscover.open(key, active)
        RcloneDiscover.goTo(CloudSearchScoping.discoverPath(scope, remote, folder))
    }
}

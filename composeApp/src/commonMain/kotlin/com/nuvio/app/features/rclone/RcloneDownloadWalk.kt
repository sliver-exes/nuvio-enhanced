package com.nuvio.app.features.rclone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The listing behind "Download folder" for a remote with no index. One slice is [depth] levels of one folder (rclone's
 * MaxDepth, capped at RcloneRpcPolicy.MAX_LIST_DEPTH); the folders at the cut come back in IndexPage.folders and are
 * sliced in turn, so a tree deeper than one slice is read to the bottom. Every slice is one operations/list call, so the
 * tpslimit applies to each. Shared by RcloneLibrary and the rclone simulation.
 */
internal object RcloneDownloadWalk {
    /**
     * Videos under [folder]. [list] returns the raw answer for one slice request, or null when it is too big to read.
     * Null overall when a slice cannot be read or more than [maxSlices] are needed: a failure, never a short list.
     */
    suspend fun videos(
        remote: String,
        folder: String,
        depth: Int,
        includeSubfolders: Boolean,
        maxSlices: Int,
        list: suspend (String) -> String?,
    ): List<IndexHit>? {
        val videos = ArrayList<IndexHit>()
        val pending = ArrayDeque<String>().apply { add(folder) }
        val seen = HashSet<String>().apply { add(folder) }
        var slices = 0
        while (pending.isNotEmpty()) {
            if (++slices > maxSlices) return null
            val base = pending.removeFirst()
            val output = list(base) ?: return null
            val page = withContext(Dispatchers.Default) { RcloneIndexListing.parse(output, base, depth) }
            page.entries
                .filter { it.kind == INDEX_KIND_VIDEO }
                .mapTo(videos) { RcloneLiveLogic.hitFor(remote, it.path, it.size) }
            if (includeSubfolders) page.folders.filter { seen.add(it) }.forEach { pending.add(it) }
        }
        return videos
    }
}

package com.nuvio.app.features.rclone

/**
 * Where a cloud search looks: [folder] of [remote] and everything below it. [remote] null = every active remote (the
 * Library > Cloud root, [folder] ""). Inside the folder browser it is `RcloneDiscover.resolve(scope, path)`.
 */
internal data class CloudSearchScope(val remote: String?, val folder: String = "")

/** The answer of [RcloneCloudSearch.run]. */
internal class CloudSearchResult(
    /** Cards for the matching files: Movie / Series cards, plus Folder cards for folders whose name matches. */
    val cards: List<CloudCard>,
    /** Remotes whose rows came from a live listing because the index did not hold the folder; empty when index only. */
    val liveFrom: List<String> = emptyList(),
    /** A live listing failed (or the index run is incomplete) so the rows are the index's, maybe missing some. */
    val incomplete: Boolean = false,
)

/**
 * Cloud-only search. Never calls the addon search ([com.nuvio.app.features.search.SearchRepository]) and returns only
 * "rclone:" ids. Index first ([RcloneIndexing.searchUnder]); a folder the index has not listed is read live once
 * ([RcloneLibrary.listForDownload], recursive, under the tpslimit) and filtered with the same word-AND rule.
 */
internal object RcloneCloudSearch {
    const val MIN_QUERY_LENGTH = 2
    const val DEBOUNCE_MS = 300L
    const val LIMIT = 200

    /** True when [query] is long enough to run (trimmed). Callers debounce by [DEBOUNCE_MS] and cancel the previous job. */
    fun isRunnable(query: String): Boolean = query.trim().length >= MIN_QUERY_LENGTH

    /** Suspends until done; cancellable. Not runnable queries give an empty result. */
    suspend fun run(scope: CloudSearchScope, query: String): CloudSearchResult {
        TODO("step 2")
    }
}

package com.nuvio.app.features.rclone

import kotlinx.coroutines.CancellationException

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

/** What a cloud search reads. The app's is [RcloneCloudSearchSource]; the simulation puts its own store and rclone behind it. */
internal interface CloudSearchSource {
    /** The remotes switched on. */
    val remotes: List<String>

    suspend fun searchUnder(query: String, remotes: List<String>, folder: String, limit: Int): List<IndexHit>

    /** The index holds all of [folder] of [remote] ([RcloneIndexing.folderListed]). */
    suspend fun folderListed(remote: String, folder: String): Boolean

    /** The remote has no finished index run or folders still unlisted ([RcloneSeriesDownloadLogic.indexIncomplete]). */
    suspend fun indexIncomplete(remote: String): Boolean

    /** Every video in [folder] of [remote] and below, one recursive listing; null when it failed. */
    suspend fun listLive(remote: String, folder: String): List<IndexHit>?

    fun prefs(): RcloneBrowseState
}

internal object RcloneCloudSearchSource : CloudSearchSource {
    override val remotes: List<String> get() = RcloneLibrary.activeRemotes.value

    override suspend fun searchUnder(query: String, remotes: List<String>, folder: String, limit: Int): List<IndexHit> =
        RcloneIndexing.searchUnder(query, remotes, folder, limit)

    override suspend fun folderListed(remote: String, folder: String): Boolean = RcloneIndexing.folderListed(remote, folder)

    override suspend fun indexIncomplete(remote: String): Boolean =
        RcloneSeriesDownloadLogic.indexIncomplete(RcloneIndexing.state.value.status, listOf(remote))

    override suspend fun listLive(remote: String, folder: String): List<IndexHit>? =
        RcloneLibrary.listForDownload(remote, folder, includeSubfolders = true)

    override fun prefs(): RcloneBrowseState = RcloneBrowsePrefs.state.value
}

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

    /**
     * The rule the index applies: every word of [query] is inside the file name or its folder path (case, accents and
     * punctuation ignored). The live fallback filters with it so both sources answer alike.
     */
    fun matches(hit: IndexHit, query: String): Boolean {
        val words = RcloneNameParser.normalizeTitle(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val text = RcloneNameParser.normalizeTitle(hit.name + " " + RclonePaths.parent(hit.path))
        return words.all { it in text }
    }

    /** True when [path] is [folder] or inside it, on a folder boundary ("Shows" never holds "Shows2/a.mkv"). */
    fun isUnder(path: String, folder: String): Boolean = folder.isEmpty() || path.startsWith("$folder/")

    /** Suspends until done; cancellable. Not runnable queries give an empty result. */
    suspend fun run(scope: CloudSearchScope, query: String): CloudSearchResult = run(scope, query, RcloneCloudSearchSource)

    /** [run] over [source]. */
    suspend fun run(scope: CloudSearchScope, query: String, source: CloudSearchSource): CloudSearchResult {
        if (!isRunnable(query)) return CloudSearchResult(emptyList())
        val active = source.remotes
        val remotes = if (scope.remote == null) active else active.filter { it == scope.remote }
        if (remotes.isEmpty()) return CloudSearchResult(emptyList())
        val prefs = source.prefs()
        val hits = ArrayList<IndexHit>()
        val live = ArrayList<String>()
        var incomplete = false
        for (remote in remotes) {
            val fromIndex = suspend { source.searchUnder(query, listOf(remote), scope.folder, LIMIT) }
            val needsLive = !source.folderListed(remote, scope.folder) || source.indexIncomplete(remote)
            if (!needsLive) {
                hits += fromIndex()
                continue
            }
            val all = try {
                source.listLive(remote, scope.folder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (all == null) {
                // The live call failed: the index's rows stand, marked incomplete.
                hits += fromIndex()
                incomplete = true
            } else {
                live += remote
                hits += all
                    .filter { isUnder(it.path, scope.folder) && matches(it, query) }
                    .filterNot { RcloneExclude.isExcluded(it.path, prefs.excluded(remote)) }
                    .take(LIMIT)
            }
        }
        val unique = RcloneIndexDedupe.acrossRemotes(hits.distinctBy { it.remote to it.path }, remotes)
        val folders = unique
            .flatMap { hit -> foldersBelow(scope.folder, hit.path).map { hit.remote to it } }
            .distinct()
            .filter { (_, folder) -> RcloneFolderFilter.matches(RclonePaths.name(folder), query) }
        return CloudSearchResult(RcloneCloudLibrary.build(unique, folders, remotes, prefs), live, incomplete)
    }

    /** The folders of [path] strictly below [scopeFolder], outermost first. */
    private fun foldersBelow(scopeFolder: String, path: String): List<String> {
        val parts = RclonePaths.parent(path).split('/').filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var acc = ""
        for (part in parts) {
            acc = RclonePaths.join(acc, part)
            if (scopeFolder.isEmpty() || acc.startsWith("$scopeFolder/")) out += acc
        }
        return out
    }
}

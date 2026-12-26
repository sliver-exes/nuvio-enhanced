package com.nuvio.app.features.rclone

import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.search.DiscoverCatalogOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_discover_all_active
import org.jetbrains.compose.resources.getString

/** The Discover type that lists the cloud (rclone) files. */
internal const val RCLONE_DISCOVER_TYPE = "cloud"

private const val ALL_KEY = "cloud:all"

/** A cloud file as a catalogue id: "rclone:<remote>:<escaped path>". Details and streams recognise it by the prefix. */
internal data class RcloneItemRef(val remote: String, val path: String) {
    fun encode(): String = PREFIX + escape(remote) + ":" + escape(path)

    companion object {
        const val PREFIX = "rclone:"

        fun isRcloneId(id: String?): Boolean = id?.startsWith(PREFIX) == true

        fun parse(id: String?): RcloneItemRef? {
            if (id == null || !id.startsWith(PREFIX)) return null
            val body = id.removePrefix(PREFIX)
            val colon = body.indexOf(':')
            if (colon <= 0 || colon == body.lastIndex) return null
            return RcloneItemRef(unescape(body.substring(0, colon)) ?: return null, unescape(body.substring(colon + 1)) ?: return null)
        }

        // Ids travel in routes and storage keys: keep the characters that split or end them out of the path.
        private val escapes = listOf("%" to "%25", ":" to "%3A", "/" to "%2F", "?" to "%3F", "#" to "%23", "&" to "%26", " " to "%20")

        private fun escape(path: String): String = escapes.fold(path) { text, (raw, coded) -> text.replace(raw, coded) }

        private fun unescape(text: String): String? {
            // The reverse order, with "%25" last so that "%2520" comes back as "%20" and not as a space.
            var out = text
            for ((raw, coded) in escapes.asReversed()) out = out.replace(coded, raw)
            return out.takeIf { it.isNotEmpty() }
        }
    }
}

/** What a cloud file is called in lists: the parsed title with year or SxxEyy, else the file name. */
internal fun cloudDisplayName(hit: IndexHit): String {
    val title = hit.title?.takeIf { it.isNotBlank() } ?: return hit.name
    val season = hit.season
    val episode = hit.episode
    val tail = when {
        episode != null -> " S" + (season ?: 1).toString().padStart(2, '0') + "E" + episode.toString().padStart(2, '0')
        hit.year != null -> " (${hit.year})"
        else -> ""
    }
    return title + tail
}

internal fun IndexHit.toMetaPreview(): MetaPreview =
    MetaPreview(id = RcloneItemRef(remote, path).encode(), type = "movie", name = cloudDisplayName(this))

/** The folder under the path bar: names sorted like a file manager, folders first on screen. */
internal class CloudFolderView(
    val folders: List<String>,
    val videos: List<IndexHit>,
)

internal data class RcloneDiscoverState(
    /** null: every active remote; else the one remote. */
    val scope: String? = null,
    val activeRemotes: List<String> = emptyList(),
    /** For [scope] null the first segment is the remote; "" is the list of remotes. */
    val path: String = "",
    val view: CloudFolderView = CloudFolderView(emptyList(), emptyList()),
    val loading: Boolean = false,
    val query: String = "",
    val hits: List<IndexHit> = emptyList(),
) {
    val searching: Boolean get() = query.isNotBlank()
}

/**
 * Discover's Type "Cloud": browsing and searching the local index of the active remotes. Nothing here calls rclone.
 * With the scope "All active" the top level lists the remotes and the path starts with the remote's name.
 */
internal object RcloneDiscover {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(RcloneDiscoverState())
    val state: StateFlow<RcloneDiscoverState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    /** The catalogue entries of the Type: "All active" and one per active remote. */
    fun catalogOptions(active: List<String>): List<DiscoverCatalogOption> {
        if (active.isEmpty()) return emptyList()
        val all = runBlocking { getString(Res.string.rclone_discover_all_active) }
        return (listOf(ALL_KEY to all) + active.map { "cloud:$it" to it }).map { (key, label) ->
            DiscoverCatalogOption(
                key = key,
                addonName = "rclone",
                manifestUrl = "",
                type = RCLONE_DISCOVER_TYPE,
                catalogId = key.removePrefix("cloud:"),
                catalogName = label,
            )
        }
    }

    /** The remote a catalogue key stands for; null for "All active". */
    fun remoteOf(catalogKey: String?): String? = catalogKey?.takeIf { it != ALL_KEY }?.removePrefix("cloud:")

    /** Called when the Type is Cloud and the catalogue or the active remotes change. Starts at the top. */
    fun open(catalogKey: String?, active: List<String>) {
        val remote = remoteOf(catalogKey)?.takeIf { it in active }
        val current = _state.value
        if (current.scope == remote && current.activeRemotes == active && catalogKey != null) return
        _state.value = RcloneDiscoverState(scope = remote, activeRemotes = active, query = current.query)
        load("")
        if (current.query.isNotBlank()) search(current.query)
    }

    fun goTo(path: String) = load(path)

    fun enter(folder: String) = load(if (_state.value.path.isEmpty()) folder else _state.value.path + "/" + folder)

    fun up() = load(parentOf(_state.value.path))

    fun refresh() = load(_state.value.path)

    private fun load(path: String) {
        loadJob?.cancel()
        val current = _state.value
        _state.update { it.copy(path = path, loading = true) }
        loadJob = scope.launch {
            val view = try {
                folderView(current.scope, current.activeRemotes, path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CloudFolderView(emptyList(), emptyList())
            }
            _state.update { if (it.path == path) it.copy(view = view, loading = false) else it }
        }
    }

    /** Empty query clears the results; the Discover search box feeds this while Type is Cloud. */
    fun search(query: String) {
        searchJob?.cancel()
        val text = query.trim()
        _state.update { it.copy(query = text, hits = if (text.isEmpty()) emptyList() else it.hits) }
        if (text.isEmpty()) return
        searchJob = scope.launch {
            val current = _state.value
            val remotes = current.scope?.let { listOf(it) } ?: current.activeRemotes
            val hits = try {
                RcloneIndexing.search(text, remotes, limit = CATALOG_PAGE_SIZE * 4)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { if (it.query == text) it.copy(hits = hits) else it }
        }
    }

    internal fun parentOf(path: String): String = path.substringBeforeLast('/', "")

    /** Pure part of the folder listing: which remote and which folder of it a path means. Null: the remote list. */
    internal fun resolve(scope: String?, path: String): Pair<String, String>? =
        if (scope != null) {
            scope to path
        } else if (path.isEmpty()) {
            null
        } else {
            path.substringBefore('/') to path.substringAfter('/', "")
        }

    private suspend fun folderView(scope: String?, active: List<String>, path: String): CloudFolderView {
        val target = resolve(scope, path) ?: return CloudFolderView(active.sortedWith(RcloneListing.naturalOrder), emptyList())
        val children = RcloneIndexing.children(target.first, target.second)
        return CloudFolderView(
            folders = children.folders.sortedWith(RcloneListing.naturalOrder),
            videos = children.videos.sortedWith(compareBy(RcloneListing.naturalOrder) { it.name }),
        )
    }
}

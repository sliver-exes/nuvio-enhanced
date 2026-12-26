package com.nuvio.app.features.rclone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the user set while browsing the cloud index: the Titles toggle, excluded folders and folder type hints. */
internal data class RcloneBrowseState(
    val titlesView: Boolean = false,
    /** Folders as a grid of tiles (the default) or as a list. */
    val gridView: Boolean = true,
    /** Remote to the excluded folders (paths from the remote's root). */
    val exclude: Map<String, List<String>> = emptyMap(),
    /** Remote to folder path to hint. */
    val hints: Map<String, Map<String, FolderHint>> = emptyMap(),
) {
    fun excluded(remote: String): List<String> = exclude[remote].orEmpty()

    fun hintsOf(remote: String): Map<String, FolderHint> = hints[remote].orEmpty()

    fun withExcluded(remote: String, path: String, on: Boolean): RcloneBrowseState {
        val list = excluded(remote)
        val next = if (on) (if (path in list) list else list + path) else list - path
        return copy(exclude = if (next.isEmpty()) exclude - remote else exclude + (remote to next))
    }

    fun withHint(remote: String, path: String, hint: FolderHint?): RcloneBrowseState {
        val map = hintsOf(remote)
        val next = if (hint == null) map - path else map + (path to hint)
        return copy(hints = if (next.isEmpty()) hints - remote else hints + (remote to next))
    }
}

@Serializable
private data class BrowseFile(
    val titles: Boolean = false,
    val grid: Boolean = true,
    val exclude: Map<String, List<String>> = emptyMap(),
    val hints: Map<String, Map<String, String>> = emptyMap(),
)

internal object RcloneBrowseCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(text: String?): RcloneBrowseState {
        if (text.isNullOrBlank()) return RcloneBrowseState()
        return try {
            val file = json.decodeFromString<BrowseFile>(text)
            RcloneBrowseState(
                titlesView = file.titles,
                gridView = file.grid,
                exclude = file.exclude.filterValues { it.isNotEmpty() },
                hints = file.hints.mapValues { (_, byPath) ->
                    byPath.mapNotNull { (path, key) -> FolderHint.fromKey(key)?.let { path to it } }.toMap()
                }.filterValues { it.isNotEmpty() },
            )
        } catch (e: Exception) {
            RcloneBrowseState()
        }
    }

    fun encode(state: RcloneBrowseState): String = json.encodeToString(
        BrowseFile(
            titles = state.titlesView,
            grid = state.gridView,
            exclude = state.exclude,
            hints = state.hints.mapValues { (_, byPath) -> byPath.mapValues { it.value.key } },
        ),
    )
}

/** The persisted [RcloneBrowseState]. Small file in the app's rclone folder; read once, written on every change. */
internal object RcloneBrowsePrefs {
    private const val FILE = "browse-prefs.json"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(RcloneBrowseCodec.decode(runCatching { RcloneFiles.read(FILE) }.getOrNull()))
    val state: StateFlow<RcloneBrowseState> = _state.asStateFlow()

    fun excluded(remote: String): List<String> = _state.value.excluded(remote)

    fun setTitlesView(on: Boolean) = change { it.copy(titlesView = on) }

    fun setGridView(on: Boolean) = change { it.copy(gridView = on) }

    fun setExcluded(remote: String, path: String, on: Boolean) = change { it.withExcluded(remote, path, on) }

    fun setHint(remote: String, path: String, hint: FolderHint?) = change { it.withHint(remote, path, hint) }

    private fun change(edit: (RcloneBrowseState) -> RcloneBrowseState) {
        _state.update(edit)
        val text = RcloneBrowseCodec.encode(_state.value)
        scope.launch { runCatching { RcloneFiles.write(FILE, text) } }
    }
}

package com.nuvio.app.features.rclone

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogDefinition
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_recent_row
import org.jetbrains.compose.resources.getString

/**
 * The Home row "New in your Cloud": the files the last index run added, newest first. It is an ordinary Home catalogue
 * row (same settings page, order and hide switch as the others) that reads the local index and the metadata cache only:
 * no rclone call and no online lookup. A file with a matched title shows its poster; any other shows its name and badges.
 */
internal object RcloneRecent {
    const val HOME_KEY = "rclone:recent"
    private const val ROW_LIMIT = 18
    private const val OWNER = "rclone:cloud"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val itemsFlow = MutableStateFlow<List<MetaPreview>>(emptyList())
    private var started = false

    private val _revision = MutableStateFlow(0)

    /** Changes whenever the row's content does, so Home rebuilds its row list. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun isHomeKey(key: String): Boolean = key == HOME_KEY

    /** Loads the row now and again whenever the active remotes change. Safe to call more than once. */
    fun start() {
        if (started) return
        started = true
        scope.launch { RcloneLibrary.activeRemotes.collect { reload() } }
    }

    /** An index run finished: the row may have new files. */
    fun onIndexRun() {
        scope.launch { reload() }
    }

    private suspend fun reload() {
        val remotes = RcloneLibrary.activeRemotes.value
        val next = try {
            val hits = RcloneIndexing.recentlyAdded(remotes, ROW_LIMIT)
            hits.map { hit -> preview(hit, RcloneArt.cached(hit.path, hit.name)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (next != itemsFlow.value) {
            itemsFlow.value = next
            _revision.update { it + 1 }
        }
    }

    /** The Home definition of the row, or none while there is nothing to show. */
    fun homeDefinitions(): List<HomeCatalogDefinition> {
        if (itemsFlow.value.isEmpty()) return emptyList()
        val title = runBlocking { getString(Res.string.rclone_recent_row) }
        return listOf(
            HomeCatalogDefinition(
                key = HOME_KEY,
                defaultTitle = title,
                catalogName = title,
                addonName = "rclone",
                manifestUrl = OWNER,
                type = "movie",
                catalogId = "recent",
                supportsPagination = false,
                descriptorSignature = "rclone-recent|${_revision.value}",
            ),
        )
    }

    fun section(definition: HomeCatalogDefinition): HomeCatalogSection = HomeCatalogSection(
        key = definition.key,
        title = definition.defaultTitle,
        subtitle = definition.addonName,
        addonName = definition.addonName,
        target = CatalogTarget.Addon(
            manifestUrl = definition.manifestUrl,
            contentType = definition.type,
            catalogId = definition.catalogId,
            genre = null,
            supportsPagination = false,
        ),
        items = itemsFlow.value,
        availableItemCount = itemsFlow.value.size,
        hasMore = false,
    )

    /** The row card of a file: its poster when the title is known, else the name with the badges under it. */
    internal fun preview(hit: IndexHit, info: RcloneMatchInfo?): MetaPreview {
        val base = hit.toMetaPreview()
        val poster = info?.posterUrl?.takeIf { it.isNotBlank() }
        return if (poster != null) {
            base.copy(
                poster = poster,
                rawPosterUrl = poster,
                name = if (hit.episode == null) info.title else base.name,
                releaseInfo = info.year?.toString(),
            )
        } else {
            base.copy(releaseInfo = hit.badges.trim().ifEmpty { null })
        }
    }
}

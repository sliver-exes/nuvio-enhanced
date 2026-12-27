package com.nuvio.app.features.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.rclone.IndexHit
import com.nuvio.app.features.rclone.RcloneIndexing
import com.nuvio.app.features.rclone.hitSubtitle
import com.nuvio.app.features.rclone.toMetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.search_cloud_row_see_all
import nuvio.composeapp.generated.resources.search_cloud_row_title
import org.jetbrains.compose.resources.stringResource

/** Pure rules of the "In your cloud" row in normal search. */
internal object CloudSearchRowLogic {
    const val MIN_QUERY_LENGTH = 2
    const val LIMIT = 10

    /** Extra rows asked from the index so that duplicates across remotes still leave [LIMIT] distinct files. */
    const val FETCH = 40

    /** False without active remotes (no config) or with a query shorter than [MIN_QUERY_LENGTH]: the index is then never opened. */
    fun shouldSearch(query: String, activeRemotes: Collection<String>): Boolean =
        activeRemotes.isNotEmpty() && query.trim().length >= MIN_QUERY_LENGTH

    /** The same file (name and size) on several remotes shows once; the best-ranked copy wins. */
    fun rows(hits: List<IndexHit>): List<IndexHit> =
        hits.distinctBy { it.name to it.size }.take(LIMIT)

    /** Index-only lookup; [search] is not called when [shouldSearch] is false. */
    suspend fun resolve(
        query: String,
        activeRemotes: List<String>,
        search: suspend (query: String, remotes: List<String>, limit: Int) -> List<IndexHit>,
    ): List<IndexHit> {
        if (!shouldSearch(query, activeRemotes)) return emptyList()
        return rows(search(query.trim(), activeRemotes, FETCH))
    }
}

internal object CloudSearchRow {
    private val _hits = MutableStateFlow<List<IndexHit>>(emptyList())
    val hits: StateFlow<List<IndexHit>> = _hits.asStateFlow()

    fun shouldSearch(query: String, activeRemotes: Collection<String>): Boolean =
        CloudSearchRowLogic.shouldSearch(query, activeRemotes)

    fun clear() {
        if (_hits.value.isNotEmpty()) _hits.value = emptyList()
    }

    /** Runs in the caller's coroutine, so a new query cancels it; reads the local index only. */
    suspend fun load(query: String, activeRemotes: List<String>) {
        val found = try {
            CloudSearchRowLogic.resolve(query, activeRemotes) { q, remotes, limit ->
                RcloneIndexing.search(q, remotes, limit = limit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        _hits.value = found
    }
}

/** Hidden when [hits] is empty. */
internal fun LazyListScope.cloudSearchRowItem(
    hits: List<IndexHit>,
    onOpen: (MetaPreview) -> Unit,
    onSeeAll: () -> Unit,
) {
    if (hits.isEmpty()) return
    item(key = "search_cloud_row") {
        Column(modifier = Modifier.padding(bottom = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.search_cloud_row_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(onClick = onSeeAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text(
                        text = stringResource(Res.string.search_cloud_row_see_all),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(hits, key = { it.remote + ":" + it.path }) { hit ->
                    Surface(
                        modifier = Modifier.width(220.dp).clickable { onOpen(hit.toMetaPreview()) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Movie,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = hit.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                hitSubtitle(hit)?.let {
                                    Text(
                                        text = it,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

package com.nuvio.app.features.streams

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import com.nuvio.app.core.memory.AppMemoryRelief
import com.nuvio.app.core.ui.ArtworkBackdrop
import com.nuvio.app.core.ui.LocalOnBackdrop
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.backdropControlColor
import com.nuvio.app.core.ui.centeredVerticalBarPadding
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.glass.LocalLiquidGlassBackdrop
import com.nuvio.app.core.ui.glass.ambientLiquidGlass
import com.nuvio.app.core.ui.glass.isAmbientLiquidGlassActive
import com.nuvio.app.core.ui.glass.nuvioBackdropSource
import com.nuvio.app.core.ui.glass.rememberNuvioBackdrop
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.rememberArtworkBackdrop
import com.nuvio.app.core.ui.shimmer
import com.nuvio.app.features.archive.pick.ArchivePeekFlow
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.toastMessage
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.isTorrentDownloadCandidate
import com.nuvio.app.features.party.PartyAutoplaySettings
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.servers.serverDownloadMessage
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.navigation.LocalUseNativeNavigation
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Fork-only stream list UI (fork:streams): moved out of StreamsScreen.kt so the upstream file keeps only hooks.

/** Streams that name another season stay out of the list; this row, always shown, brings them in or hides them again. */
@Composable
internal fun OtherSeasonsRow(
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onBackground,
    showRes: StringResource = Res.string.streams_show_other_seasons,
    hideRes: StringResource = Res.string.streams_hide_other_seasons,
) {
    Box(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        TextButton(onClick = onClick) {
            Text(
                text = stringResource(
                    if (expanded) hideRes else showRes,
                    count,
                ),
                color = color.copy(alpha = 0.75f),
            )
        }
    }
}

/** Shown inside the tab of an addon that returned nothing or failed: why, and a retry of only that addon. */
@Composable
internal fun EmptyAddonTab(group: AddonStreamGroup) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = group.error?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.streams_addon_no_streams),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
            maxLines = 3,
        )
        if (StreamsRepository.canRetryAddon(group)) {
            TextButton(onClick = { StreamsRepository.retryAddon(group.addonId) }) {
                Text(stringResource(Res.string.action_retry))
            }
        }
    }
}

/** One row per addon that failed, timed out or found nothing, with a button that asks only that addon again. */
internal fun LazyListScope.retryAddonRows(groups: List<AddonStreamGroup>) {
    groups.filter { StreamsRepository.canRetryAddon(it) }.forEach { group ->
        item(key = "retry_${group.addonId}", contentType = "retry_addon") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = group.displayName(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    maxLines = 1,
                )
                TextButton(onClick = { StreamsRepository.retryAddon(group.addonId) }) {
                    Text(stringResource(Res.string.action_retry))
                }
            }
        }
    }
}


internal data class PinnedFirstStreamGroups(
    val pinnedGroups: List<AddonStreamGroup>,
    val remainingGroups: List<AddonStreamGroup>,
)

internal fun splitPinnedSources(
    groups: List<AddonStreamGroup>,
    pinnedSourceIds: List<String>,
): PinnedFirstStreamGroups {
    val (downloaded, nonDownloaded) = groups.splitOwnSources()
    if (pinnedSourceIds.isEmpty()) return PinnedFirstStreamGroups(downloaded, nonDownloaded)

    val pinnedRank = HashMap<String, Int>(pinnedSourceIds.size)
    pinnedSourceIds.forEachIndexed { index, key ->
        if (key !in pinnedRank) pinnedRank[key] = index
    }

    val pinned = mutableListOf<Pair<Int, AddonStreamGroup>>()
    val remaining = mutableListOf<AddonStreamGroup>()

    nonDownloaded.forEach { group ->
        val isDebridGroup = group.addonId.startsWith("debrid:")
        val pinnedStreams = if (isDebridGroup) {
            emptyMap()
        } else {
            group.streams
                .filterNot { stream -> stream.isAddonDebridCandidate && stream.isDirectDebridStream }
                .groupBy { stream ->
                    PinnedStreamSourcesRepository.sourceKeyFor(
                        addonId = group.addonId,
                        sourceName = stream.sourceName,
                    )
                }
                .filterKeys { key -> key in pinnedRank }
        }

        if (pinnedStreams.isEmpty()) {
            remaining += group
            return@forEach
        }

        val pinnedUrls = pinnedStreams.values.flatten().toSet()
        pinnedStreams.forEach { (key, streams) ->
            pinned += pinnedRank.getValue(key) to group.copy(
                addonName = streams.firstOrNull()?.sourceName?.takeIf { it.isNotBlank() }
                    ?: group.addonName,
                streams = streams,
                isLoading = false,
                error = null,
            )
        }

        val leftovers = group.streams.filterNot { it in pinnedUrls }
        if (leftovers.isNotEmpty() || group.isLoading) {
            remaining += group.copy(streams = leftovers)
        }
    }

    return PinnedFirstStreamGroups(
        pinnedGroups = downloaded + pinned.sortedBy { it.first }.map { it.second },
        remainingGroups = remaining,
    )
}


internal data class StreamSearchResult(
    val uiState: StreamsUiState,
    val isEmptyBecauseOfSearch: Boolean,
    /** With a language picked: streams naming no language, kept for a collapsed section. */
    val unlistedGroups: List<AddonStreamGroup> = emptyList(),
)

/**
 * The list after the search words and the picked languages. The "not listed" part is scoped exactly like the visible
 * list (the addon tab and the season switch of [StreamsUiState.filteredGroups]), so it never offers another addon's or
 * another season's streams.
 */
internal fun computeStreamSearchResult(
    uiState: StreamsUiState,
    query: String,
    enabled: Boolean,
    languages: Set<String>,
    languageTitles: List<String>,
): StreamSearchResult {
    val terms = if (enabled) query.trim().lowercase().split(' ').filter { it.isNotEmpty() } else emptyList()
    if (terms.isEmpty() && languages.isEmpty()) return StreamSearchResult(uiState, isEmptyBecauseOfSearch = false)
    val searched = if (terms.isEmpty()) uiState.groups else uiState.groups.map { group ->
        group.copy(streams = group.streams.filter { it.matchesSearchTerms(terms) })
    }
    val split = splitByLanguages(searched, languages, languageTitles)
    val filtered = uiState.copy(groups = split.matching)
    val unlisted = uiState.copy(groups = split.unlisted).filteredGroups.filter { it.streams.isNotEmpty() }
    return StreamSearchResult(
        uiState = filtered,
        isEmptyBecauseOfSearch = uiState.hasAnyStreams && !filtered.hasAnyStreams && unlisted.isEmpty(),
        unlistedGroups = unlisted,
    )
}

@Composable
internal fun rememberStreamSearchResult(
    uiState: StreamsUiState,
    query: String,
    enabled: Boolean,
    languages: Set<String> = emptySet(),
    languageTitles: List<String> = emptyList(),
): StreamSearchResult {
    val terms = enabled && query.isNotBlank()
    if (!terms && languages.isEmpty()) return remember(uiState) { StreamSearchResult(uiState, isEmptyBecauseOfSearch = false) }
    // Detecting languages reads every stream's text: done off the main thread, and the previous result stays until the new one lands.
    val seeded = remember { BooleanArray(1) }
    val result by produceState(StreamSearchResult(uiState, isEmptyBecauseOfSearch = false), uiState, query, enabled, languages, languageTitles) {
        if (seeded[0]) delay(StreamsRecomputeDebounceMs) // fork:perf:streams-debounce
        seeded[0] = true
        value = withContext(Dispatchers.Default) { computeStreamSearchResult(uiState, query, enabled, languages, languageTitles) }
    }
    return result
}

private fun StreamItem.matchesSearchTerms(terms: List<String>): Boolean {
    val haystack = buildString {
        name?.let { append(it).append(' ') }
        title?.let { append(it).append(' ') }
        description?.let { append(it).append(' ') }
        sourceName?.let { append(it).append(' ') }
        append(addonName).append(' ')
        behaviorHints.filename?.let { append(it).append(' ') }
        badges.forEach { badge -> append(badge.name).append(' ') }
    }.lowercase()
    return terms.all { haystack.contains(it) }
}

@Composable
internal fun StreamSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trailingContent: (@Composable () -> Unit)? = if (query.isEmpty()) null else {
        {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.streams_search_clear),
                    tint = MaterialTheme.nuvio.colors.textMuted,
                )
            }
        }
    }
    if (!isAmbientLiquidGlassActive()) {
        NuvioInputField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = stringResource(Res.string.streams_search_placeholder),
            modifier = modifier,
            trailingContent = trailingContent,
        )
        return
    }
    val tokens = MaterialTheme.nuvio
    val fieldShape = RoundedCornerShape(NuvioTokens.Radius.lg)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(fieldShape)
            .ambientLiquidGlass(
                shape = fieldShape,
                tint = StreamGlassTint,
                fallback = tokens.colors.surfaceCard,
                blurRadius = 14.dp,
                refractionHeight = 8.dp,
                staticFromBackdrop = true,
            ),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = fieldShape,
            placeholder = {
                Text(
                    text = stringResource(Res.string.streams_search_placeholder),
                    color = tokens.colors.textMuted,
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.colors.textPrimary),
            trailingIcon = trailingContent,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = tokens.colors.borderFocus,
                unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                cursorColor = tokens.colors.accent,
            ),
        )
    }
}

@Composable
internal fun StreamSearchEmptyBlock(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.streams_search_no_results),
            color = MaterialTheme.nuvio.colors.textMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(24.dp),
        )
    }
}

/** The source name to show; the downloaded copy is labelled here because it's built outside composition. */
@Composable
internal fun AddonStreamGroup.displayName(): String =
    displayAddonName(addonId, displayName ?: addonName)

@Composable
internal fun StreamItem.displayAddonName(): String =
    displayAddonName(addonId, addonName)

@Composable
internal fun displayAddonName(addonId: String, addonName: String): String =
    when (addonId) {
        DOWNLOADED_ADDON_ID -> stringResource(Res.string.provider_downloaded)
        RCLONE_ADDON_ID -> stringResource(Res.string.provider_rclone)
        else -> addonName
    }

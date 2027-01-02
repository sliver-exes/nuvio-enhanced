package com.nuvio.app.features.streams

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.player.languageLabelResForCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_tab_all
import nuvio.composeapp.generated.resources.streams_language_multi
import org.jetbrains.compose.resources.stringResource

/** The languages last picked on the Streams screen, kept per profile. */
internal object StreamLanguagePreference {
    private const val SEPARATOR = ","

    private val _saved = MutableStateFlow<Set<String>>(emptySet())
    val saved: StateFlow<Set<String>> = _saved.asStateFlow()
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _saved.value = decode(StreamBadgeSettingsStorage.loadStreamLanguages())
    }

    fun onProfileChanged() {
        loaded = false
        ensureLoaded()
    }

    fun set(languages: Set<String>) {
        ensureLoaded()
        _saved.value = languages
        StreamBadgeSettingsStorage.saveStreamLanguages(encode(languages))
    }

    internal fun encode(languages: Set<String>): String = languages.sorted().joinToString(SEPARATOR)

    internal fun decode(stored: String?): Set<String> =
        stored?.split(SEPARATOR)?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
}

internal class StreamLanguageOrder { var codes: List<String> = emptyList() }

internal data class StreamLanguageFilterState(
    val options: List<StreamLanguageOption>,
    /** The remembered picks, including ones this tab has no streams of. */
    val saved: Set<String> = emptySet(),
    /** What filters the list: the saved languages the current list has, none when the row is hidden. */
    val active: Set<String>,
    /** Movie and episode titles blanked out of stream text before languages are read. */
    val titles: List<String> = emptyList(),
) {
    val visible: Boolean get() = options.size >= MIN_LANGUAGE_CHIPS
}

/** The language options of the streams now listed, and which of the remembered picks apply to them. */
internal fun streamLanguageFilterState(
    streams: List<StreamItem>,
    saved: Set<String>,
    titles: List<String> = emptyList(),
): StreamLanguageFilterState {
    val options = streamLanguageOptions(streams, titles)
    val state = StreamLanguageFilterState(options, saved, restoredLanguageSelection(saved, options), titles)
    return if (state.visible) state else state.copy(active = emptySet())
}

@Composable
internal fun rememberStreamLanguageFilter(uiState: StreamsUiState, titles: List<String> = emptyList()): StreamLanguageFilterState {
    LaunchedEffect(Unit) { StreamLanguagePreference.ensureLoaded() }
    val saved by StreamLanguagePreference.saved.collectAsStateWithLifecycle()
    val streams = remember(uiState) { uiState.allStreams }
    // Chip order is per tab and per request: counted once, then only appended to while streams load.
    val order = remember(uiState.requestToken, uiState.selectedFilter) { StreamLanguageOrder() }
    // Reading every stream's text happens off the main thread; the last state stays on screen until the next one lands.
    val seeded = remember { BooleanArray(1) }
    val state by produceState(StreamLanguageFilterState(options = emptyList(), saved = saved, active = emptySet(), titles = titles), streams, saved, titles, order) {
        // fork:perf:streams-debounce - a burst of emissions (badge batches) restarts this, so only the last one is computed; the first run is immediate.
        if (seeded[0]) delay(StreamsRecomputeDebounceMs)
        seeded[0] = true
        value = withContext(Dispatchers.Default) {
            val next = streamLanguageFilterState(streams, saved, titles)
            val ordered = stableLanguageOrder(order.codes, next.options)
            if (next.visible) order.codes = ordered.map { it.code }
            next.copy(options = ordered)
        }
    }
    return state
}

@Composable
internal fun StreamLanguageRow(
    state: StreamLanguageFilterState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
) {
    if (!state.visible) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            label = stringResource(Res.string.collections_tab_all),
            isSelected = state.active.isEmpty(),
            onClick = { StreamLanguagePreference.set(emptySet()) },
        )
        state.options.forEach { option ->
            val name = if (option.code == StreamLanguages.MULTI) {
                stringResource(Res.string.streams_language_multi)
            } else {
                languageLabelResForCode(option.code)?.let { stringResource(it) } ?: StreamLanguages.nameOf(option.code)
            }
            val selected = option.code in state.active
            FilterChip(
                label = "$name ${option.count}",
                isSelected = selected,
                onClick = {
                    StreamLanguagePreference.set(if (selected) state.saved - option.code else state.saved + option.code)
                },
            )
        }
    }
}

/** fork:perf:streams-debounce */
internal const val StreamsRecomputeDebounceMs = 120L

package com.nuvio.app.features.fork

import androidx.compose.runtime.Composable
import com.nuvio.app.features.player.languageLabelResForCode
import com.nuvio.app.features.streams.ChipSection
import com.nuvio.app.features.streams.StreamLanguageFilterState
import com.nuvio.app.features.streams.StreamLanguagePreference
import com.nuvio.app.features.streams.StreamLanguageRow
import com.nuvio.app.features.streams.StreamLanguages
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_language_multi
import nuvio.composeapp.generated.resources.streams_language_section
import org.jetbrains.compose.resources.stringResource

/** The audio-language filter lives in the filter sheet as a section; the chip row on the screen is gone. */
internal object ForkStreamAudioFilter {
    /** The chip row: only when there is no filter sheet to hold it (smart sorting off). */
    @Composable
    fun Row(state: StreamLanguageFilterState, inSheet: Boolean) {
        if (!inSheet) StreamLanguageRow(state)
    }

    /** The sheet's Reset also clears the audio languages (the section counts in the button badge like the others). */
    fun reset() {
        if (StreamLanguagePreference.saved.value.isNotEmpty()) StreamLanguagePreference.set(emptySet())
    }

    /** The "Audio language" section of the filter sheet, next to the file-size filter. Nothing without languages. */
    @Composable
    fun Section(state: StreamLanguageFilterState?) {
        if (state == null || !state.visible) return
        val multi = stringResource(Res.string.streams_language_multi)
        val names = state.options.associate { option ->
            option.code to when {
                option.code == StreamLanguages.MULTI -> multi
                else -> languageLabelResForCode(option.code)?.let { stringResource(it) } ?: StreamLanguages.nameOf(option.code)
            }
        }
        ChipSection(
            title = stringResource(Res.string.streams_language_section),
            options = state.options.map { it.code },
            selected = state.active,
            label = { code -> "${names[code].orEmpty()} ${state.options.firstOrNull { it.code == code }?.count ?: ""}".trim() },
            onToggle = { code ->
                StreamLanguagePreference.set(if (code in state.active) state.saved - code else state.saved + code)
            },
        )
    }
}

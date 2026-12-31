package com.nuvio.app.features.details

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HeroTrailerSurface {
    Home,
    Details,
}

object HeroTrailerAudioState {
    private val states = HeroTrailerSurface.entries.associateWith { MutableStateFlow(true) }

    fun muted(surface: HeroTrailerSurface): StateFlow<Boolean> = state(surface).asStateFlow()

    // Upstream's Details code calls these without a surface; they act on the Details surface.
    val muted: StateFlow<Boolean> get() = muted(HeroTrailerSurface.Details) // fork:streams:trailer-surface

    fun toggleMuted() = toggleMuted(HeroTrailerSurface.Details) // fork:streams:trailer-surface

    fun toggleMuted(surface: HeroTrailerSurface) {
        val state = state(surface)
        state.value = !state.value
    }

    fun applyStartMuted(surface: HeroTrailerSurface, muted: Boolean) {
        state(surface).value = muted
    }

    private fun state(surface: HeroTrailerSurface): MutableStateFlow<Boolean> =
        states.getValue(surface)
}

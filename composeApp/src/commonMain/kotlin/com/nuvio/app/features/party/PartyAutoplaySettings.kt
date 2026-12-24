package com.nuvio.app.features.party

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal expect object PartyAutoplayStorage {
    fun load(): Boolean?
    fun save(enabled: Boolean)
}

/** Guests start the host's shared stream on their own when their stream list has the same URL. Off by default. */
internal object PartyAutoplaySettings {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _enabled.value = PartyAutoplayStorage.load() ?: false
    }

    fun onProfileChanged() {
        loaded = false
        _enabled.value = false
    }

    fun setEnabled(value: Boolean) {
        ensureLoaded()
        _enabled.value = value
        PartyAutoplayStorage.save(value)
    }
}

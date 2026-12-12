package com.nuvio.app.core.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sheds shader work during playback when the system warns about memory.
 *
 * The engines publish the load the user's settings ask for ([observe]) and draw
 * `base.steppedDown(steps)`. Each memory warning adds one step ([onMemoryPressure]), so the heaviest
 * shader goes first. The downgrade lasts for the playback; the saved settings are not touched.
 */
internal object PlaybackShaderGuard {
    private val _steps = MutableStateFlow(0)
    val steps: StateFlow<Int> = _steps.asStateFlow()

    private var base = ShaderLoad()

    /** The load the user's settings ask for. A different one (the user changed a setting) restarts the downgrade. */
    fun observe(requested: ShaderLoad) {
        if (requested == base) return
        base = requested
        _steps.value = 0
    }

    /** Start of a playback: nothing is shed yet. */
    fun reset() {
        base = ShaderLoad()
        _steps.value = 0
    }

    /**
     * Drops one more shader step if one is active. Returns the load now drawn, or null when there was
     * nothing left to drop.
     */
    fun onMemoryPressure(): ShaderLoad? {
        val next = base.steppedDown(_steps.value).stepDown() ?: return null
        _steps.value += 1
        return next
    }
}

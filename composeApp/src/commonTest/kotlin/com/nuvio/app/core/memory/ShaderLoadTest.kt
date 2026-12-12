package com.nuvio.app.core.memory

import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.player.VideoEnhanceMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShaderLoadTest {
    private val everything = ShaderLoad(
        heavyAnimePreset = 3,
        enhanceMode = VideoEnhanceMode.UpscaleSharpen,
    )

    @Test
    fun laddersDownHeaviestFirstAndEndsAtNothing() {
        val steps = generateSequence(everything) { it.stepDown() }.toList()
        assertEquals(
            listOf(
                everything,
                // Anime4K M -> S
                ShaderLoad(animeUpscale = true, animeLineSharpen = true, enhanceMode = VideoEnhanceMode.UpscaleSharpen),
                // Anime4K S -> off
                ShaderLoad(enhanceMode = VideoEnhanceMode.UpscaleSharpen),
                // FSR goes, CAS stays
                ShaderLoad(enhanceMode = VideoEnhanceMode.Sharpen),
                // CAS last
                ShaderLoad(),
            ),
            steps,
        )
        assertNull(ShaderLoad().stepDown())
    }

    @Test
    fun steppedDownStopsWhenNothingIsLeft() {
        assertEquals(ShaderLoad(), everything.steppedDown(99))
        assertEquals(everything, everything.steppedDown(0))
    }

    @Test
    fun isActiveFollowsAnyShader() {
        assertFalse(ShaderLoad().isActive)
        assertTrue(ShaderLoad(animeUpscale = true).isActive)
        assertTrue(ShaderLoad(enhanceMode = VideoEnhanceMode.Sharpen).isActive)
    }

    @Test
    fun fromSettingsScopesAnimeAndReadsPresets() {
        val settings = PlayerSettingsUiState(animePresetIndex = 2, videoEnhanceMode = VideoEnhanceMode.Sharpen)
        assertEquals(
            ShaderLoad(heavyAnimePreset = 2, enhanceMode = VideoEnhanceMode.Sharpen),
            ShaderLoad.from(settings, animeScoped = true, heavyPresets = true),
        )
        // Not anime: only Video enhance applies.
        assertEquals(
            ShaderLoad(enhanceMode = VideoEnhanceMode.Sharpen),
            ShaderLoad.from(settings, animeScoped = false, heavyPresets = true),
        )
        // Android has no heavy presets.
        assertEquals(
            ShaderLoad(enhanceMode = VideoEnhanceMode.Sharpen),
            ShaderLoad.from(settings, animeScoped = true, heavyPresets = false),
        )
        // The Fast preset is both light toggles.
        assertEquals(
            ShaderLoad(animeUpscale = true, animeLineSharpen = true),
            ShaderLoad.from(PlayerSettingsUiState(animePresetIndex = 1), animeScoped = true, heavyPresets = true),
        )
    }

    @Test
    fun guardDropsOneStepPerWarningAndRestartsWhenSettingsChange() {
        PlaybackShaderGuard.reset()
        PlaybackShaderGuard.observe(everything)
        assertEquals(0, PlaybackShaderGuard.steps.value)

        val first = PlaybackShaderGuard.onMemoryPressure()
        assertEquals(everything.stepDown(), first)
        assertEquals(1, PlaybackShaderGuard.steps.value)

        PlaybackShaderGuard.onMemoryPressure()
        PlaybackShaderGuard.onMemoryPressure()
        assertEquals(ShaderLoad(), PlaybackShaderGuard.onMemoryPressure())
        assertEquals(4, PlaybackShaderGuard.steps.value)

        // Nothing left: no further step.
        assertNull(PlaybackShaderGuard.onMemoryPressure())
        assertEquals(4, PlaybackShaderGuard.steps.value)

        // The user picks something else: back to their choice.
        PlaybackShaderGuard.observe(ShaderLoad(enhanceMode = VideoEnhanceMode.Sharpen))
        assertEquals(0, PlaybackShaderGuard.steps.value)
        PlaybackShaderGuard.reset()
    }

    @Test
    fun guardWithNoShadersReportsNothingToDrop() {
        PlaybackShaderGuard.reset()
        PlaybackShaderGuard.observe(ShaderLoad())
        assertNull(PlaybackShaderGuard.onMemoryPressure())
        assertEquals(0, PlaybackShaderGuard.steps.value)
    }
}

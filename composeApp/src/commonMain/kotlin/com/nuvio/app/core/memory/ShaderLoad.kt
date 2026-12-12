package com.nuvio.app.core.memory

import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.player.VideoEnhanceMode

/**
 * The shader work a playback asks of the GPU: the Anime4K chain and the Video enhance mode.
 *
 * Both engines build their shader list from one of these, so the memory-pressure downgrade
 * ([stepDown]) changes what is drawn on Android and iOS the same way.
 *
 * @property heavyAnimePreset 0, or 2 / 3 for the Anime4K "M" chains (Soft & Clear, Sharp & Detailed).
 * @property animeUpscale the light Anime4K "S" upscaler.
 * @property animeLineSharpen the light Anime4K "S" restore, thin and line sharpen passes.
 */
internal data class ShaderLoad(
    val heavyAnimePreset: Int = 0,
    val animeUpscale: Boolean = false,
    val animeLineSharpen: Boolean = false,
    val enhanceMode: VideoEnhanceMode = VideoEnhanceMode.Off,
) {
    val isActive: Boolean
        get() = heavyAnimePreset > 0 || animeUpscale || animeLineSharpen || enhanceMode != VideoEnhanceMode.Off

    /**
     * The next lighter load, or null when nothing is left to drop. Heaviest first: Anime4K M becomes
     * Anime4K S, then Anime4K goes off, then FSR goes (leaving CAS), and CAS goes last.
     */
    fun stepDown(): ShaderLoad? = when {
        heavyAnimePreset > 0 -> copy(heavyAnimePreset = 0, animeUpscale = true, animeLineSharpen = true)
        animeUpscale || animeLineSharpen -> copy(animeUpscale = false, animeLineSharpen = false)
        enhanceMode == VideoEnhanceMode.UpscaleSharpen -> copy(enhanceMode = VideoEnhanceMode.Sharpen)
        enhanceMode == VideoEnhanceMode.Sharpen -> copy(enhanceMode = VideoEnhanceMode.Off)
        else -> null
    }

    /** This load after [steps] downgrades (fewer if it runs out of shaders to drop). */
    fun steppedDown(steps: Int): ShaderLoad {
        var load = this
        repeat(steps) { load = load.stepDown() ?: return load }
        return load
    }

    companion object {
        /**
         * The load the user's settings ask for. [animeScoped] is whether the anime chain applies to this
         * playback. [heavyPresets] is true where the Soft & Clear / Sharp & Detailed presets exist (iOS);
         * there the Fast preset counts as both light toggles on.
         */
        fun from(settings: PlayerSettingsUiState, animeScoped: Boolean, heavyPresets: Boolean): ShaderLoad {
            val preset = if (heavyPresets) settings.animePresetIndex else 0
            return ShaderLoad(
                heavyAnimePreset = if (animeScoped) preset.takeIf { it in 2..3 } ?: 0 else 0,
                animeUpscale = animeScoped && (settings.androidAnimeUpscaleEnabled || preset == 1),
                animeLineSharpen = animeScoped && (settings.androidAnimeLineSharpenEnabled || preset == 1),
                enhanceMode = settings.videoEnhanceMode,
            )
        }
    }
}

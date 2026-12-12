package com.nuvio.app.features.player

/** Video enhance level applied to every title. Persisted as [storageValue]. */
enum class VideoEnhanceMode(val storageValue: Int) {
    Off(0),
    Sharpen(1),
    UpscaleSharpen(2),
    ;

    companion object {
        fun fromStorage(value: Int?): VideoEnhanceMode = entries.firstOrNull { it.storageValue == value } ?: Off
    }
}

/**
 * Shader list for the video enhance feature, shared by the Android libmpv and iOS mpv players.
 *
 * Sharpen is AMD FidelityFX CAS and Upscale + Sharpen adds AMD FidelityFX FSR 1.0.2 (EASU + RCAS) in front of
 * it. Both are the mpv ports by agyild, vendored with the licence header and a list of our changes in
 * `enhance/FSR.glsl` and `enhance/CAS.glsl` (credits in `licenses/fidelityfx-mpv.txt`).
 *
 * The list is the anime chain, then FSR, then CAS. The anime chain wins where they overlap: a chain
 * that already upscales (Anime4K upscale) blocks FSR so a frame is never upscaled twice, and a chain that
 * ends in the line sharpener blocks CAS so a frame is never sharpened twice. FSR and CAS hook LUMA and the
 * anime shaders hook MAIN, and mpv runs LUMA hooks first, so on screen the order is FSR, CAS, anime
 * chain whatever the list order is.
 *
 * Whether FSR actually runs is decided by the shader itself on every frame: its EASU pass has a
 * `//!WHEN` that needs the output to be larger than the source and the source to be under 2160 lines,
 * so FSR only upscales sources below the display height and skips 4K.
 */
internal object VideoEnhanceShaders {
    const val ASSET_DIR = "enhance"
    const val FSR_SHADER = "FSR.glsl"
    const val CAS_SHADER = "CAS.glsl"

    private const val ANIME_UPSCALE_PREFIX = "Anime4K_Upscale"
    private const val ANIME_SHARPEN_SHADER = "Nuvio_Line_Sharpen.glsl"

    fun isEnhanceShader(name: String): Boolean = name == FSR_SHADER || name == CAS_SHADER

    fun compose(mode: VideoEnhanceMode, animeChain: List<String>): List<String> {
        val upscale = mode == VideoEnhanceMode.UpscaleSharpen && animeChain.none { it.startsWith(ANIME_UPSCALE_PREFIX) }
        val sharpen = mode != VideoEnhanceMode.Off && ANIME_SHARPEN_SHADER !in animeChain
        return buildList {
            addAll(animeChain)
            if (upscale) add(FSR_SHADER)
            if (sharpen) add(CAS_SHADER)
        }
    }
}

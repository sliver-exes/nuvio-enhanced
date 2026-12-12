package com.nuvio.app.features.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile

/**
 * iOS Anime4K shader chains for the Swift mpv bridge.
 *
 * The in-player panel is the Android one: an upscale toggle and a line sharpen toggle, mapped to the
 * same shader list as Android's `AnimeShaders.shaderNames`. Presets from Settings add two heavier
 * chains from the official Anime4K v4.0.1 mpv chains:
 *  - Fast (1): both toggles on, the light chain the Android fork ships.
 *  - Soft & Clear (2): Mode A — Clamp, Restore M, Upscale M, pre-downscale,
 *    Upscale S.
 *  - Sharp & Detailed (3): Mode A+A — Mode A with a second Restore S +
 *    Upscale S pass and the line sharpener at the end.
 *
 * The Video enhance shaders (FSR, CAS) live in their own `files/enhance` directory and are added to the
 * chain by [VideoEnhanceShaders.compose]; [shaderPaths] writes either kind.
 *
 * The `//!WHEN` gate of every bundled `Upscale_CNN_x2` shader is rewritten
 * with a minimum 1440p target, exactly like the Android implementation, so
 * upscaling engages whenever the output reaches at least 1440p in either
 * orientation.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalResourceApi::class)
internal object IosAnimeShaders {
    private const val RESOURCE_DIR = "files/anime4k"
    private const val CLAMP_SHADER = "Anime4K_Clamp_Highlights.glsl"
    private const val RESTORE_S_SHADER = "Anime4K_Restore_CNN_S.glsl"
    private const val RESTORE_M_SHADER = "Anime4K_Restore_CNN_M.glsl"
    private const val DARKEN_SHADER = "Anime4K_Darken_HQ.glsl"
    private const val THIN_SHADER = "Anime4K_Thin_HQ.glsl"
    private const val UPSCALE_S_SHADER = "Anime4K_Upscale_CNN_x2_S.glsl"
    private const val UPSCALE_M_SHADER = "Anime4K_Upscale_CNN_x2_M.glsl"
    private const val DOWNSCALE_X2_SHADER = "Anime4K_AutoDownscalePre_x2.glsl"
    private const val DOWNSCALE_X4_SHADER = "Anime4K_AutoDownscalePre_x4.glsl"
    private const val FINAL_SHARPEN_SHADER = "Nuvio_Line_Sharpen.glsl"
    private const val UPSCALE_CONDITION = "//!WHEN OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *"

    /** Same list as Android's `AnimeShaders.shaderNames`. */
    fun shaderNames(upscaleEnabled: Boolean, lineSharpenEnabled: Boolean): List<String> = buildList {
        if (lineSharpenEnabled) addAll(listOf(RESTORE_S_SHADER, DARKEN_SHADER, THIN_SHADER))
        if (upscaleEnabled) add(UPSCALE_S_SHADER)
        if (lineSharpenEnabled) add(FINAL_SHARPEN_SHADER)
    }

    /** Shader file names, in application order, for the heavier [preset] (2..3). */
    fun shaderNames(preset: Int): List<String> = when (preset) {
        2 -> listOf(
            CLAMP_SHADER,
            RESTORE_M_SHADER,
            UPSCALE_M_SHADER,
            DOWNSCALE_X2_SHADER,
            DOWNSCALE_X4_SHADER,
            UPSCALE_S_SHADER,
        )
        3 -> listOf(
            CLAMP_SHADER,
            RESTORE_M_SHADER,
            UPSCALE_M_SHADER,
            DOWNSCALE_X2_SHADER,
            DOWNSCALE_X4_SHADER,
            RESTORE_S_SHADER,
            UPSCALE_S_SHADER,
            FINAL_SHARPEN_SHADER,
        )
        else -> emptyList()
    }

    /** (upscale, lineSharpen) flags describing [preset], for status display. */
    fun chainFlags(preset: Int): Pair<Boolean, Boolean> = when (preset) {
        2 -> true to false
        3 -> true to true
        else -> false to false
    }

    /** Writes [names] to the temporary directory and returns their paths, skipping files that fail to prepare. */
    suspend fun shaderPaths(names: List<String>): List<String> {
        if (names.isEmpty()) return emptyList()
        return withContext(Dispatchers.Default) {
            names.mapNotNull { name ->
                runCatching {
                    val resourceDirectory = resourceDirectory(name)
                    val directory = NSTemporaryDirectory().trimEnd('/') + "/" + resourceDirectory.substringAfterLast('/')
                    NSFileManager.defaultManager.createDirectoryAtPath(
                        directory,
                        withIntermediateDirectories = true,
                        attributes = null,
                        error = null,
                    )
                    var source = Res.readBytes("$resourceDirectory/$name").decodeToString()
                    if (name == UPSCALE_S_SHADER || name == UPSCALE_M_SHADER) {
                        source = withMinimumUpscaleTarget(source)
                    }
                    val path = "$directory/$name"
                    val written = NSString.create(string = source).writeToFile(
                        path,
                        atomically = true,
                        encoding = NSUTF8StringEncoding,
                        error = null,
                    )
                    if (written) path else null
                }.getOrNull()
            }
        }
    }

    private fun resourceDirectory(name: String): String =
        if (VideoEnhanceShaders.isEnhanceShader(name)) "files/${VideoEnhanceShaders.ASSET_DIR}" else RESOURCE_DIR

    private fun withMinimumUpscaleTarget(source: String): String {
        val condition = "$UPSCALE_CONDITION " +
            "2560 MAIN.w / 1.200 > 1440 MAIN.h / 1.200 > * + " +
            "1440 MAIN.w / 1.200 > 2560 MAIN.h / 1.200 > * + 0 >"
        return source.replace(UPSCALE_CONDITION + "\n", condition + "\n")
    }
}

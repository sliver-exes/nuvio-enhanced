package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class VideoEnhanceShadersTest {
    private val fast = listOf(
        "Anime4K_Restore_CNN_S.glsl",
        "Anime4K_Darken_HQ.glsl",
        "Anime4K_Thin_HQ.glsl",
        "Anime4K_Upscale_CNN_x2_S.glsl",
        "Nuvio_Line_Sharpen.glsl",
    )
    private val softAndClear = listOf(
        "Anime4K_Clamp_Highlights.glsl",
        "Anime4K_Restore_CNN_M.glsl",
        "Anime4K_Upscale_CNN_x2_M.glsl",
        "Anime4K_AutoDownscalePre_x2.glsl",
        "Anime4K_AutoDownscalePre_x4.glsl",
        "Anime4K_Upscale_CNN_x2_S.glsl",
    )

    @Test
    fun offAddsNothing() {
        assertEquals(emptyList(), VideoEnhanceShaders.compose(VideoEnhanceMode.Off, emptyList()))
        assertEquals(fast, VideoEnhanceShaders.compose(VideoEnhanceMode.Off, fast))
    }

    @Test
    fun sharpenIsCasOnly() {
        assertEquals(listOf("CAS.glsl"), VideoEnhanceShaders.compose(VideoEnhanceMode.Sharpen, emptyList()))
    }

    @Test
    fun upscaleSharpenIsFsrThenCas() {
        assertEquals(
            listOf("FSR.glsl", "CAS.glsl"),
            VideoEnhanceShaders.compose(VideoEnhanceMode.UpscaleSharpen, emptyList()),
        )
    }

    @Test
    fun animeUpscaleBlocksFsrAndLineSharpenerBlocksCas() {
        assertEquals(fast, VideoEnhanceShaders.compose(VideoEnhanceMode.UpscaleSharpen, fast))
        assertEquals(fast, VideoEnhanceShaders.compose(VideoEnhanceMode.Sharpen, fast))
    }

    @Test
    fun animeChainWithoutSharpenerStillGetsCas() {
        assertEquals(
            softAndClear + "CAS.glsl",
            VideoEnhanceShaders.compose(VideoEnhanceMode.UpscaleSharpen, softAndClear),
        )
    }

    @Test
    fun animeSharpenOnlyChainKeepsItsOrderAndGetsFsrBeforeCas() {
        val sharpenOnly = listOf(
            "Anime4K_Restore_CNN_S.glsl",
            "Anime4K_Darken_HQ.glsl",
            "Anime4K_Thin_HQ.glsl",
            "Nuvio_Line_Sharpen.glsl",
        )
        assertEquals(
            sharpenOnly + "FSR.glsl",
            VideoEnhanceShaders.compose(VideoEnhanceMode.UpscaleSharpen, sharpenOnly),
        )
    }

    @Test
    fun onlyTheTwoFidelityFxFilesAreEnhanceShaders() {
        assertEquals(true, VideoEnhanceShaders.isEnhanceShader("FSR.glsl"))
        assertEquals(true, VideoEnhanceShaders.isEnhanceShader("CAS.glsl"))
        assertEquals(false, VideoEnhanceShaders.isEnhanceShader("Nuvio_Line_Sharpen.glsl"))
    }

    @Test
    fun storageValuesRoundTripAndUnknownFallsBackToOff() {
        VideoEnhanceMode.entries.forEach {
            assertEquals(it, VideoEnhanceMode.fromStorage(it.storageValue))
        }
        assertEquals(VideoEnhanceMode.Off, VideoEnhanceMode.fromStorage(null))
        assertEquals(VideoEnhanceMode.Off, VideoEnhanceMode.fromStorage(9))
    }
}

package com.nuvio.app.features.audiosync

import com.nuvio.app.features.audiosync.asr.SpeechSegmenter
import kotlin.test.Test
import kotlin.test.assertEquals

class SpeechSegmenterMinLengthTest {
    private fun feed(segmenter: SpeechSegmenter, from: Int, frames: Int, probability: Float) {
        val chunk = FloatArray(SileroVad.CHUNK_SAMPLES)
        for (i in 0 until frames) segmenter.onChunk(from + i, chunk, probability)
    }

    @Test
    fun `speech of six frames right after a reset is kept even without preroll`() {
        val starts = mutableListOf<Int>()
        val segmenter = SpeechSegmenter { startFrame, _ -> starts += startFrame }
        feed(segmenter, from = 10, frames = 6, probability = 0.9f)
        segmenter.flush()
        assertEquals(listOf(10), starts)
    }

    @Test
    fun `five frames of speech are still too short`() {
        val starts = mutableListOf<Int>()
        val segmenter = SpeechSegmenter { startFrame, _ -> starts += startFrame }
        feed(segmenter, from = 10, frames = 5, probability = 0.9f)
        segmenter.flush()
        assertEquals(emptyList(), starts)
    }
}

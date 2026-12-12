@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import android.app.Application
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NoRangeExtractorsFactoryTest {
    private val http = Uri.parse("https://example.com/video.mkv")

    @Test
    fun noRangeHeadersAreDetectedCaseInsensitively() {
        assertTrue(isNoRangeHttpResponse(http, mapOf("Content-Length" to listOf("5"))))
        assertFalse(isNoRangeHttpResponse(http, mapOf("accept-ranges" to listOf("bytes"))))
        assertFalse(isNoRangeHttpResponse(http, mapOf("Content-Range" to listOf("bytes 0-4/5"))))
        assertTrue(isNoRangeHttpResponse(http, mapOf("Accept-Ranges" to listOf("none"))))
    }

    @Test
    fun missingHeadersOrLocalFilesAreNotTreatedAsNoRange() {
        assertFalse(isNoRangeHttpResponse(http, emptyMap()))
        assertFalse(isNoRangeHttpResponse(Uri.parse("file:///sdcard/video.mkv"), mapOf("Content-Length" to listOf("5"))))
    }

    @Test
    fun factoryPicksTheNoRangeSetOnlyWithoutRangeSupport() {
        val empty = arrayOf<Extractor>()
        val marked = arrayOf<Extractor>(MatroskaExtractor())
        fun factory(result: Array<Extractor>) = object : ExtractorsFactory {
            override fun createExtractors() = result
            override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>) = result
        }
        val wrapper = NoRangeAwareExtractorsFactory(factory(empty), noRange = { factory(marked) })

        assertEquals(0, wrapper.createExtractors(http, mapOf("Accept-Ranges" to listOf("bytes"))).size)
        assertEquals(1, wrapper.createExtractors(http, mapOf("Content-Length" to listOf("5"))).size)
        assertEquals(0, wrapper.createExtractors().size)
    }

    @Test
    fun matroskaFlagFactoryBuildsExtractors() {
        val flagged = DefaultExtractorsFactory().setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
        assertTrue(flagged.createExtractors(http, mapOf("Content-Length" to listOf("5"))).any { it is MatroskaExtractor })
    }
}

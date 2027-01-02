package com.nuvio.app.features.fork

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ForkMediaInfoTest {
    private fun props(vararg pairs: Pair<String, String>): (String) -> String? {
        val map = pairs.toMap()
        return { map[it] }
    }

    private fun ForkInfoSection.value(key: ForkInfoKey): String? = rows.firstOrNull { it.key == key }?.value

    @Test
    fun bitrateFormatting() {
        assertEquals("8.5 Mbps", forkFormatBitrate(8_500_000))
        assertEquals("8 Mbps", forkFormatBitrate(8_000_000))
        assertEquals("1 Mbps", forkFormatBitrate(1_000_000))
        assertEquals("640 kbps", forkFormatBitrate(640_000))
        assertEquals("999 kbps", forkFormatBitrate(999_400))
        assertEquals("900 bps", forkFormatBitrate(900))
        assertNull(forkFormatBitrate(0))
        assertNull(forkFormatBitrate(-5))
    }

    @Test
    fun averageBitrateNeedsSizeAndDuration() {
        assertEquals(8_000_000L, forkAverageBitrate(10_000_000, 10_000))
        assertNull(forkAverageBitrate(null, 10_000))
        assertNull(forkAverageBitrate(10_000_000, null))
        assertNull(forkAverageBitrate(10_000_000, 0))
    }

    @Test
    fun channelLayout() {
        assertEquals("Mono", forkFormatChannels(1, null))
        assertEquals("Stereo", forkFormatChannels(2, null))
        assertEquals("5.1", forkFormatChannels(6, null))
        assertEquals("7.1", forkFormatChannels(8, null))
        assertEquals("10 channels", forkFormatChannels(10, null))
        assertEquals("5.1", forkFormatChannels(6, "5.1(side)"))
        assertEquals("7.1", forkFormatChannels(8, "7.1"))
        assertEquals("Stereo", forkFormatChannels(null, "stereo"))
        assertNull(forkFormatChannels(null, null))
        assertNull(forkFormatChannels(0, ""))
    }

    @Test
    fun dynamicRangeLabel() {
        assertEquals("HDR10", forkDynamicRange(ForkVideoRaw(transfer = "pq")))
        assertEquals("HDR10+", forkDynamicRange(ForkVideoRaw(transfer = "pq", hdr10Plus = true)))
        assertEquals("HLG", forkDynamicRange(ForkVideoRaw(transfer = "hlg")))
        assertEquals("SDR", forkDynamicRange(ForkVideoRaw(transfer = "sdr")))
        assertEquals("Dolby Vision (profile 8)", forkDynamicRange(ForkVideoRaw(transfer = "pq", dolbyVisionProfile = "8")))
        assertNull(forkDynamicRange(ForkVideoRaw()))
        assertNull(forkDynamicRange(ForkVideoRaw(dolbyVisionProfile = "0")))
    }

    @Test
    fun mpvGammaAndPixelFormat() {
        assertEquals("pq", forkTransferOfMpvGamma("pq"))
        assertEquals("sdr", forkTransferOfMpvGamma("bt.1886"))
        assertNull(forkTransferOfMpvGamma("auto"))
        assertNull(forkTransferOfMpvGamma(null))
        assertEquals(10, forkBitDepthOfPixelFormat("yuv420p10le"))
        assertEquals(12, forkBitDepthOfPixelFormat("yuv420p12"))
        assertEquals(8, forkBitDepthOfPixelFormat("yuv420p"))
        assertNull(forkBitDepthOfPixelFormat("videotoolbox"))
    }

    @Test
    fun sizeDurationAndFrameRate() {
        assertEquals("1.4 GB", forkFormatFileSize(1_500_000_000))
        assertEquals("712 MB", forkFormatFileSize(712L * 1024 * 1024))
        assertNull(forkFormatFileSize(0))
        assertEquals("2:29:36", forkFormatDuration(8_976_000))
        assertEquals("0:59", forkFormatDuration(59_000))
        assertNull(forkFormatDuration(0))
        assertEquals("23.976 fps", forkFormatFrameRate(23.976))
        assertEquals("24 fps", forkFormatFrameRate(24.0))
        assertEquals("29.97 fps", forkFormatFrameRate(29.97))
    }

    @Test
    fun hostOfUrlDropsPathQueryAndCredentials() {
        assertEquals("cdn.example.com", forkHostOfUrl("https://user:pw@cdn.example.com:8443/a/b.mkv?token=secret"))
        assertEquals("example.com", forkHostOfUrl("http://example.com"))
        assertNull(forkHostOfUrl("file:///sdcard/a.mkv"))
        assertNull(forkHostOfUrl("/sdcard/a.mkv"))
        assertNull(forkHostOfUrl(null))
    }

    @Test
    fun mpvPropertiesBecomeRows() {
        val raw = forkMpvMediaRaw(
            props(
                "file-format" to "matroska,webm",
                "file-size" to "3000000000",
                "duration" to "7200.0",
                "hwdec-current" to "mediacodec",
                "video-params/gamma" to "pq",
                "video-params/primaries" to "bt.2020",
                "video-params/pixelformat" to "yuv420p10le",
                "video-params/dw" to "3840",
                "video-params/dh" to "2160",
                "track-list/count" to "4",
                "track-list/0/type" to "video",
                "track-list/0/selected" to "yes",
                "track-list/0/codec" to "hevc",
                "track-list/0/demux-w" to "3840",
                "track-list/0/demux-h" to "2160",
                "track-list/0/demux-fps" to "23.976",
                "track-list/0/decoder-desc" to "hevc (HEVC)",
                "track-list/1/type" to "audio",
                "track-list/1/selected" to "yes",
                "track-list/1/default" to "yes",
                "track-list/1/codec" to "eac3",
                "track-list/1/demux-channel-count" to "6",
                "track-list/1/demux-channels" to "5.1(side)",
                "track-list/1/demux-samplerate" to "48000",
                "track-list/1/lang" to "eng",
                "track-list/2/type" to "audio",
                "track-list/2/codec" to "aac",
                "track-list/2/demux-channel-count" to "2",
                "track-list/2/lang" to "fra",
                "track-list/3/type" to "sub",
                "track-list/3/codec" to "subrip",
                "track-list/3/lang" to "eng",
                "track-list/3/forced" to "yes",
            ),
        )
        val sections = forkMediaInfoSections(raw, "cdn.example.com")
        val general = sections.first { it.kind == ForkSectionKind.General }
        assertEquals("Matroska", general.value(ForkInfoKey.Container))
        assertEquals("2.8 GB", general.value(ForkInfoKey.FileSize))
        assertEquals("3.3 Mbps", general.value(ForkInfoKey.Bitrate))
        assertEquals("2:00:00", general.value(ForkInfoKey.Duration))
        assertEquals("cdn.example.com", general.value(ForkInfoKey.Source))

        val video = sections.first { it.kind == ForkSectionKind.Video }
        assertEquals("H.265 (HEVC)", video.value(ForkInfoKey.Codec))
        assertEquals("3840 × 2160 (4K)", video.value(ForkInfoKey.Resolution))
        assertNull(video.value(ForkInfoKey.DisplayResolution), "display size equal to the original is not repeated")
        assertEquals("23.976 fps", video.value(ForkInfoKey.FrameRate))
        assertEquals("10-bit", video.value(ForkInfoKey.BitDepth))
        assertEquals("HDR10", video.value(ForkInfoKey.DynamicRange))
        assertEquals("BT.2020", video.value(ForkInfoKey.ColorSpace))
        assertEquals("hardware", video.value(ForkInfoKey.Decoding))

        val audio = sections.filter { it.kind == ForkSectionKind.Audio }
        assertEquals(2, audio.size)
        assertTrue(audio[0].selected)
        assertFalse(audio[1].selected)
        assertEquals("E-AC-3", audio[0].value(ForkInfoKey.Codec))
        assertEquals("5.1", audio[0].value(ForkInfoKey.Channels))
        assertEquals("48 kHz", audio[0].value(ForkInfoKey.SampleRate))
        assertEquals("eng", audio[0].value(ForkInfoKey.Language))
        assertEquals("Stereo", audio[1].value(ForkInfoKey.Channels))

        val subs = sections.filter { it.kind == ForkSectionKind.Subtitle }
        assertEquals(1, subs.size)
        assertEquals("SubRip (SRT)", subs[0].value(ForkInfoKey.Codec))
        assertTrue(subs[0].rows.any { it.key == ForkInfoKey.Forced && it.flag })
    }

    @Test
    fun missingFieldsAreHiddenNotGuessed() {
        val raw = ForkMediaRaw(
            video = ForkVideoRaw(codec = "h264", width = 1280, height = 720),
            audio = listOf(ForkAudioRaw(codec = "aac")),
        )
        val sections = forkMediaInfoSections(raw, null)
        assertTrue(sections.none { it.kind == ForkSectionKind.General }, "no size, duration, container or host: no File section")
        val video = sections.single { it.kind == ForkSectionKind.Video }
        assertEquals(listOf(ForkInfoKey.Codec, ForkInfoKey.Resolution), video.rows.map { it.key })
        val audio = sections.single { it.kind == ForkSectionKind.Audio }
        assertEquals(listOf(ForkInfoKey.Codec), audio.rows.map { it.key })
    }

    @Test
    fun differentDisplayResolutionIsShown() {
        val raw = ForkMediaRaw(video = ForkVideoRaw(width = 1440, height = 1080, displayWidth = 1920, displayHeight = 1080))
        val video = forkMediaInfoSections(raw, null).single()
        assertEquals("1440 × 1080 (1080p)", video.value(ForkInfoKey.Resolution))
        assertEquals("1920 × 1080 (1080p)", video.value(ForkInfoKey.DisplayResolution))
    }

    @Test
    fun emptyRawGivesNoSections() {
        assertTrue(forkMediaInfoSections(ForkMediaRaw(), null).isEmpty())
        assertTrue(forkMediaInfoSections(forkMpvMediaRaw { null }, null).isEmpty())
    }

    @Test
    fun undeterminedLanguageIsHidden() {
        val raw = ForkMediaRaw(audio = listOf(ForkAudioRaw(codec = "aac", language = "und")))
        assertNull(forkMediaInfoSections(raw, null).single().value(ForkInfoKey.Language))
    }
}

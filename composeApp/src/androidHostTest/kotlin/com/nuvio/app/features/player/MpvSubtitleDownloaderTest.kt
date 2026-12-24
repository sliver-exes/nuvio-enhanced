package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvSubtitleDownloaderTest {

    @Test
    fun onlyHeaderGatedWebSubtitlesNeedALocalCopy() {
        val headers = mapOf("Referer" to "https://host.example/")
        assertTrue(MpvSubtitleDownloader.needsLocalCopy("https://sub.example/a.srt", headers))
        assertTrue(MpvSubtitleDownloader.needsLocalCopy("HTTP://sub.example/a.srt", headers))
        assertFalse(MpvSubtitleDownloader.needsLocalCopy("https://sub.example/a.srt", null))
        assertFalse(MpvSubtitleDownloader.needsLocalCopy("https://sub.example/a.srt", emptyMap()))
        assertFalse(MpvSubtitleDownloader.needsLocalCopy("file:///sdcard/a.srt", headers))
        assertFalse(MpvSubtitleDownloader.needsLocalCopy("content://downloads/a.srt", headers))
    }
}

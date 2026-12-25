package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class SelectBufferedUrlsTest {
    private val urls = setOf(
        "https://cdn.example/movie.mkv",
        "file:///storage/emulated/0/Movies/a.mkv",
        "content://com.android.externalstorage.documents/tree/x/document/y",
        "http://127.0.0.1:11470/hash/0",
    )

    @Test
    fun localFilesAreNeverBufferedEvenWithTheTogglesOn() {
        assertEquals(
            setOf("https://cdn.example/movie.mkv", "http://127.0.0.1:11470/hash/0"),
            selectBufferedUrls(urls, userEnabledBuffering = true),
        )
    }

    @Test
    fun withoutTogglesOnlyRemoteHttpIsBuffered() {
        assertEquals(setOf("https://cdn.example/movie.mkv"), selectBufferedUrls(urls, userEnabledBuffering = false))
    }
}

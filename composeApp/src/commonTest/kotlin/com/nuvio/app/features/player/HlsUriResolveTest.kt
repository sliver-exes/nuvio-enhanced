package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class HlsUriResolveTest {
    @Test
    fun relativeUriIgnoresSlashInMasterQuery() {
        assertEquals(
            "https://cdn.example/path/v1/index.m3u8",
            absolutizeHlsUri("https://cdn.example/path/master.m3u8?sig=a/b", "v1/index.m3u8"),
        )
    }

    @Test
    fun rootRelativeAndAbsoluteUrisStillResolve() {
        assertEquals(
            "https://cdn.example/v1/index.m3u8",
            absolutizeHlsUri("https://cdn.example/path/master.m3u8?x=/y", "/v1/index.m3u8"),
        )
        assertEquals(
            "https://other.example/a.m3u8",
            absolutizeHlsUri("https://cdn.example/path/master.m3u8", "https://other.example/a.m3u8"),
        )
    }
}

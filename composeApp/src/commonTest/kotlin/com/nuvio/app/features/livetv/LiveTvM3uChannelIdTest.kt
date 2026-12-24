package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LiveTvM3uChannelIdTest {

    private val playlist = LiveTvPlaylist(
        id = "playlist:one",
        name = "One",
        type = LiveTvPlaylistType.Url,
        source = "http://example.com/list.m3u",
    )

    private fun idOf(channels: List<LiveTvChannel>, name: String) = channels.first { it.name == name }.id

    @Test
    fun idsDoNotChangeWhenChannelsAreInsertedBefore() {
        val before = parseM3uPlaylist(
            """
            #EXTM3U
            #EXTINF:-1,Alpha
            http://example.com/alpha.ts
            #EXTINF:-1,Beta
            http://example.com/beta.ts
            """.trimIndent(),
            playlist,
        )
        val after = parseM3uPlaylist(
            """
            #EXTM3U
            #EXTINF:-1,New
            http://example.com/new.ts
            #EXTINF:-1,Alpha
            http://example.com/alpha.ts
            #EXTINF:-1,Beta
            http://example.com/beta.ts
            """.trimIndent(),
            playlist,
        )

        assertEquals(idOf(before, "Alpha"), idOf(after, "Alpha"))
        assertEquals(idOf(before, "Beta"), idOf(after, "Beta"))
    }

    @Test
    fun sameGuideIdAndNameGetNumberedSuffixInOrder() {
        val channels = parseM3uPlaylist(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="news",News
            http://example.com/news-hd.ts
            #EXTINF:-1 tvg-id="news",News
            http://example.com/news-sd.ts
            """.trimIndent(),
            playlist,
        )

        assertEquals(2, channels.size)
        assertEquals("${channels[0].id}#2", channels[1].id)
    }

    @Test
    fun guideIdKeepsTheIdWhenTheLinkChanges() {
        fun parse(url: String) = parseM3uPlaylist(
            "#EXTM3U\n#EXTINF:-1 tvg-id=\"news\",News\n$url",
            playlist,
        ).single().id

        assertEquals(parse("http://a.example.com/x?token=1"), parse("http://a.example.com/x?token=2"))
    }

    @Test
    fun legacyIdIsReportedForMigration() {
        val entry = parseM3uPlaylistEntries(
            "#EXTM3U\n#EXTINF:-1,Alpha\nhttp://example.com/alpha.ts",
            playlist,
        ).single()

        assertTrue(entry.legacyId.startsWith("live:"))
        assertTrue(entry.legacyId.endsWith(":0"))
        assertNotEquals(entry.legacyId, entry.channel.id)
    }

    @Test
    fun linesThatAreNotLinksAreNotChannels() {
        val channels = parseM3uPlaylist(
            "#EXTM3U\n#EXTINF:-1,Alpha\nhttp://example.com/alpha.ts\n...[truncated]",
            playlist,
        )

        assertEquals(listOf("Alpha"), channels.map { it.name })
    }
}

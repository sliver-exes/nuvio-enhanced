package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnimeAudioVariantsTest {
    @Test
    fun labelsSubAndDubFromText() {
        assertEquals("Japanese (Sub)", animeAudioLabel(emptySet(), "gogo 1080p sub"))
        assertEquals("English (Dub)", animeAudioLabel(emptySet(), "gogo 1080p dub"))
        assertEquals("Italian (Dub)", animeAudioLabel(setOf("it"), "x [dubbed]"))
        assertEquals("Japanese (Sub)", animeAudioLabel(setOf("ja"), "x japanese"))
        assertNull(animeAudioLabel(setOf("en"), "plain 1080p"))
    }

    private fun stream(id: String, name: String) =
        StreamItem(name = name, url = "https://x/$id.m3u8", addonName = "A", addonId = "a")

    @Test
    fun needsTwoVariantsAndMarksCurrent() {
        val sub = stream("1", "Anime 1080p Sub")
        val dub = stream("2", "Anime 1080p Dub")
        val current = PlayerCurrentStream(url = sub.url, addonId = "a")
        assertEquals(emptyList(), buildAnimeAudioVariants(listOf(sub), current))
        val variants = buildAnimeAudioVariants(listOf(sub, dub), current)
        assertEquals(listOf("Japanese (Sub)", "English (Dub)"), variants.map { it.label })
        assertEquals(listOf(true, false), variants.map { it.isCurrent })
        assertEquals(dub, variants[1].stream)
    }
}

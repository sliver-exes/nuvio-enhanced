package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The 4.3.0 review fixes of the language filter: scoped "not listed" row, Multi streams kept, one read per stream. */
class StreamLanguageRegression430Test {
    private fun stream(title: String, addon: String, otherSeason: Boolean = false) =
        StreamItem(name = null, title = title, addonName = addon, addonId = addon, otherSeason = otherSeason)

    private fun group(addon: String, vararg streams: StreamItem) =
        AddonStreamGroup(addonName = addon, addonId = addon, streams = streams.toList())

    @Test
    fun `m1 the not listed row never offers another addon or another season`() {
        val ui = StreamsUiState(
            groups = listOf(
                group("A", stream("Show S01E01 Hindi", "A"), stream("Show S01E01 1080p", "A"), stream("Show S02E05 720p", "A", otherSeason = true)),
                group("B", stream("Show S01E01 WEB", "B")),
            ),
            selectedFilter = "A",
        )
        val result = computeStreamSearchResult(ui, "", false, setOf("hi"), listOf("Show"))
        val listed = result.unlistedGroups.flatMap { it.streams }
        assertEquals(listOf("Show S01E01 1080p"), listed.map { it.title }, "only addon A, this season")
        assertTrue(result.unlistedGroups.all { it.addonId == "A" })

        val all = computeStreamSearchResult(ui.copy(selectedFilter = null, showOtherSeasons = true), "", false, setOf("hi"), listOf("Show"))
        assertEquals(3, all.unlistedGroups.sumOf { it.streams.size }, "no tab, other seasons on: everything without a language")
    }

    @Test
    fun `m3 a multi audio stream stays reachable when a language is picked`() {
        val multi = stream("Movie.2024.MULTI.1080p", "A")
        val hindi = stream("Movie 2024 Hindi", "A")
        val english = stream("Movie 2024 English", "A")
        val groups = listOf(group("A", multi, hindi, english))
        val split = splitByLanguages(groups, setOf("hi"))
        assertEquals(listOf(hindi), split.matching.single().streams)
        assertEquals(listOf(multi), split.unlisted.single().streams, "multi goes to the collapsed row")
        // Picking the Multi chip itself matches it, once.
        val onMulti = splitByLanguages(groups, setOf(StreamLanguages.MULTI))
        assertEquals(listOf(multi), onMulti.matching.single().streams)
        assertTrue(onMulti.unlisted.isEmpty())
        // A multi release that names the wanted language still matches.
        val named = stream("Movie 2024 MULTI Hindi English", "A")
        val both = splitByLanguages(listOf(group("A", named)), setOf("hi"))
        assertEquals(listOf(named), both.matching.single().streams)
        assertTrue(both.unlisted.isEmpty())
    }

    @Test
    fun `m4 a stream is read once and later passes get the same answer`() {
        val s = stream("Movie 2024 Hindi English", "A")
        val first = StreamLanguages.detect(s, listOf("Movie"))
        assertSame(first, StreamLanguages.detect(s, listOf("Movie")), "second pass is a lookup, not a parse")
        val copy = s.copy()
        assertSame(first, StreamLanguages.detect(copy, listOf("Movie")), "keyed by the text, not the object")
        assertEquals(setOf("hi", "en"), first)
        // Other titles to blank out are another question.
        assertEquals(setOf("hi", "en"), StreamLanguages.detect(s, emptyList()))
    }
}

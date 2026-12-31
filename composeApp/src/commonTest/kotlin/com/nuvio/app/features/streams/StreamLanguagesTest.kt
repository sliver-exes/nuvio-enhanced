package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StreamLanguagesTest {

    private fun stream(
        title: String? = null,
        name: String? = null,
        description: String? = null,
        addonId: String = "a",
        externalUrl: String? = null,
    ) = StreamItem(
        name = name,
        title = title,
        description = description,
        externalUrl = externalUrl,
        addonName = addonId,
        addonId = addonId,
    )

    private fun detect(vararg text: String?) = StreamLanguages.detect(*text)

    // ---- parser ----

    @Test
    fun `torrentio language line with words`() {
        val s = stream(
            name = "Torrentio\n4k",
            title = "Movie.2023.2160p.WEB-DL.DDP5.1.Atmos.x265-GRP\n👤 12 💾 14 GB ⚙️ ThePirateBay\nHindi / English",
        )
        assertEquals(setOf("hi", "en"), StreamLanguages.detect(s))
    }

    @Test
    fun `torrentio flags`() {
        assertEquals(setOf("en", "fr"), detect("Movie 1080p\n👤 5 💾 2 GB ⚙️ YTS\n🇬🇧 / 🇫🇷"))
    }

    @Test
    fun `india flag alone means hindi, but never on top of a named indian language`() {
        assertEquals(setOf("hi"), detect("Movie 1080p 🇮🇳"))
        assertEquals(setOf("ta"), detect("Movie 1080p Tamil 🇮🇳"))
    }

    @Test
    fun `mediafusion description`() {
        assertEquals(
            setOf("ta", "te", "hi"),
            detect("📀 BluRay | 🎞 x265 | 🔊 DDP5.1 | 🌐 Tamil + Telugu + Hindi"),
        )
    }

    @Test
    fun `comet style name`() {
        assertEquals(setOf("ml", "kn"), detect("[RD+] Comet 1080p", "Movie 2022 1080p WEB-DL Malayalam Kannada x264"))
    }

    @Test
    fun `hindi release names`() {
        assertEquals(
            setOf(StreamLanguages.MULTI, "hi", "en"),
            detect("Movie.2024.1080p.AMZN.WEB-DL.DUAL.Audio.[Hindi-English].DDP5.1.H.264-GRP"),
        )
        assertEquals(setOf("hi", "en"), detect("Movie 2023 1080p WEB-DL HIN-ENG x264"))
        assertEquals(setOf("hi", "ta", "te"), detect("Movie.2023.720p.HDRip.Hindi.Tamil.Telugu.x264"))
    }

    @Test
    fun `three letter codes are not read inside words or as names`() {
        assertEquals(emptySet(), detect("Engineering Marvels 1080p BluRay"))
        assertEquals(emptySet(), detect("Fight Club 1999 IT DE 1080p BluRay x264"))
        assertEquals(emptySet(), detect("Tam Lin 1970 720p"))
        assertEquals(emptySet(), detect("Dan Brown Ben 10 Mal 1080p"))
        assertEquals(setOf("it"), detect("Fight Club 1999 ITA 1080p"))
    }

    @Test
    fun `subtitle languages are not audio languages`() {
        assertEquals(emptySet(), detect("Movie 1080p WEB-DL Eng Subs"))
        assertEquals(setOf("hi"), detect("Movie 1080p Hindi DD5.1 English Subs"))
        assertEquals(emptySet(), detect("Movie 1080p ESub MULTi Sub"))
    }

    @Test
    fun `multi and dual audio`() {
        assertEquals(setOf(StreamLanguages.MULTI), detect("Movie 1080p Multi Audio"))
        assertEquals(setOf(StreamLanguages.MULTI), detect("Movie 1080p Dual Audio"))
        assertEquals(setOf(StreamLanguages.MULTI), detect("Movie.1998.MULTI.1080p.BluRay"))
        assertEquals(emptySet(), detect("Movie 1080p Multi Sub"))
    }

    @Test
    fun `no language means no result`() {
        assertEquals(emptySet(), detect("Movie 2020 2160p WEB-DL DDP5.1 x265-GRP", null, ""))
    }

    @Test
    fun `reads file name too`() {
        val s = StreamItem(
            name = "x",
            addonName = "a",
            addonId = "a",
            behaviorHints = StreamBehaviorHints(filename = "Movie.2022.Hindi.1080p.mkv"),
        )
        assertEquals(setOf("hi"), StreamLanguages.detect(s))
    }

    // ---- chips ----

    private fun hindi(n: Int, addon: String = "a") = List(n) { stream(title = "Movie $it Hindi 1080p", addonId = addon) }
    private fun english(n: Int, addon: String = "a") = List(n) { stream(title = "Movie $it English 1080p", addonId = addon) }
    private fun tamil(n: Int, addon: String = "a") = List(n) { stream(title = "Movie $it Tamil 1080p", addonId = addon) }

    @Test
    fun `options are only languages found, sorted by count`() {
        val options = streamLanguageOptions(hindi(3) + english(2) + tamil(1) + stream(title = "Movie 1080p"))
        assertEquals(listOf("hi" to 3, "en" to 2, "ta" to 1), options.map { it.code to it.count })
    }

    @Test
    fun `row hides under two languages`() {
        val state = streamLanguageFilterState(hindi(4), saved = setOf("hi"))
        assertFalse(state.visible)
        assertEquals(emptySet(), state.active)
        assertTrue(streamLanguageFilterState(hindi(1) + english(1), saved = emptySet()).visible)
    }

    // ---- tabs: chips follow the tab, selection survives it ----

    private fun twoAddons(selected: String?) = StreamsUiState(
        groups = listOf(
            AddonStreamGroup(addonName = "A", addonId = "a", streams = hindi(2, "a") + english(1, "a")),
            AddonStreamGroup(addonName = "B", addonId = "b", streams = tamil(1, "b") + english(2, "b")),
        ),
        selectedFilter = selected,
    )

    @Test
    fun `counts are per tab and a language with no streams in the tab has no chip`() {
        val a = streamLanguageFilterState(twoAddons("a").allStreams, emptySet())
        assertEquals(listOf("hi" to 2, "en" to 1), a.options.map { it.code to it.count })
        val b = streamLanguageFilterState(twoAddons("b").allStreams, emptySet())
        assertEquals(listOf("en" to 2, "ta" to 1), b.options.map { it.code to it.count })
        val all = streamLanguageFilterState(twoAddons(null).allStreams, emptySet())
        assertEquals(listOf("en" to 3, "hi" to 2, "ta" to 1), all.options.map { it.code to it.count })
    }

    @Test
    fun `selection and tab combine with AND`() {
        val ui = twoAddons("a")
        val active = streamLanguageFilterState(ui.allStreams, setOf("hi", "en")).active
        assertEquals(setOf("hi", "en"), active)
        val onlyHindi = splitByLanguages(ui.filteredGroups, setOf("hi")).matching
        assertEquals(1, onlyHindi.size)
        assertEquals("a", onlyHindi.single().addonId)
        assertEquals(2, onlyHindi.single().streams.size)
    }

    @Test
    fun `selection survives a tab switch`() {
        val saved = setOf("ta")
        // Tab A has no Tamil: not applied, the tab is shown whole.
        val a = streamLanguageFilterState(twoAddons("a").allStreams, saved)
        assertEquals(emptySet(), a.active)
        assertEquals(saved, a.saved)
        val shown = splitByLanguages(twoAddons("a").filteredGroups, a.active)
        assertEquals(3, shown.matching.single().streams.size)
        assertTrue(shown.unlisted.isEmpty())
        // Back on tab B the same pick applies again.
        val b = streamLanguageFilterState(twoAddons("b").allStreams, saved)
        assertEquals(setOf("ta"), b.active)
    }

    @Test
    fun `only the picks the tab has are applied`() {
        val a = streamLanguageFilterState(twoAddons("a").allStreams, setOf("ta", "hi"))
        assertEquals(setOf("hi"), a.active)
    }

    // ---- loading: chips do not jump ----

    @Test
    fun `first show sorts by count then new languages are appended`() {
        val first = stableLanguageOrder(emptyList(), streamLanguageOptions(hindi(3) + english(2)))
        assertEquals(listOf("hi", "en"), first.map { it.code })
        // More streams arrive: English now leads by count, a new language appears. Order is kept.
        val later = stableLanguageOrder(first.map { it.code }, streamLanguageOptions(hindi(3) + english(6) + tamil(1)))
        assertEquals(listOf("hi", "en", "ta"), later.map { it.code })
        assertEquals(6, later[1].count)
    }

    @Test
    fun `a language that left the list drops out of the order`() {
        val order = stableLanguageOrder(listOf("hi", "en", "ta"), streamLanguageOptions(english(2) + hindi(1)))
        assertEquals(listOf("hi", "en"), order.map { it.code })
    }

    // ---- no playable link is lost ----

    @Test
    fun `streams with no detected language go to the unlisted section`() {
        val web = stream(title = "Watch online", externalUrl = "https://example.com/watch/123")
        val plain = stream(title = "Movie 2020 1080p")
        val hi = stream(title = "Movie 2020 Hindi")
        val en = stream(title = "Movie 2020 English")
        val groups = listOf(AddonStreamGroup(addonName = "A", addonId = "a", streams = listOf(hi, en, plain, web)))

        val split = splitByLanguages(groups, setOf("hi"))
        assertEquals(listOf(hi), split.matching.single().streams)
        assertEquals(listOf(plain, web), split.unlisted.single().streams)
        // The filter hands the very same item on: it never changes how a stream opens.
        assertSame(web, split.unlisted.single().streams[1])
        assertEquals("https://example.com/watch/123", split.unlisted.single().streams[1].externalUrl)
        // Only a stream that names another language is hidden.
        val all = split.matching.flatMap { it.streams } + split.unlisted.flatMap { it.streams }
        assertFalse(en in all)
        assertEquals(3, all.size)
    }

    @Test
    fun `nothing selected keeps everything and an empty unlisted section`() {
        val groups = listOf(AddonStreamGroup(addonName = "A", addonId = "a", streams = hindi(1) + listOf(stream(title = "Movie"))))
        val split = splitByLanguages(groups, emptySet())
        assertEquals(groups, split.matching)
        assertTrue(split.unlisted.isEmpty())
    }

    @Test
    fun `own sources stay visible in place when a language filter is on`() {
        val ownDownloaded = stream(title = "Movie.2020.1080p.mkv", addonId = DOWNLOADED_ADDON_ID)
        val ownRclone = listOf(
            stream(title = "Movie 2020 remux", addonId = RCLONE_ADDON_ID),
            stream(title = "Movie 2020 English", addonId = RCLONE_ADDON_ID),
        )
        val addon = listOf(stream(title = "Movie Hindi"), stream(title = "Movie 1080p"), stream(title = "Movie Tamil"))
        val groups = listOf(
            AddonStreamGroup(addonName = "Downloaded", addonId = DOWNLOADED_ADDON_ID, streams = listOf(ownDownloaded)),
            AddonStreamGroup(addonName = "Rclone", addonId = RCLONE_ADDON_ID, streams = ownRclone),
            AddonStreamGroup(addonName = "A", addonId = "a", streams = addon),
        )

        val split = splitByLanguages(groups, setOf("hi"))
        // Both own groups are kept whole and in their place, ahead of the addon.
        assertEquals(listOf(DOWNLOADED_ADDON_ID, RCLONE_ADDON_ID, "a"), split.matching.map { it.addonId })
        assertEquals(listOf(ownDownloaded), split.matching[0].streams)
        assertEquals(ownRclone, split.matching[1].streams)
        assertEquals(listOf(addon[0]), split.matching[2].streams)
        // Only the addon's language-less stream is in "not listed"; none of the own copies.
        assertEquals(listOf("a"), split.unlisted.map { it.addonId })
        assertEquals(listOf(addon[1]), split.unlisted.single().streams)
    }

    @Test
    fun `the movie title is not read as a language`() {
        val titles = listOf("The French Connection")
        assertEquals(setOf("hi"), StreamLanguages.detect(stream(title = "The French Connection 1971 1080p Hindi"), titles))
        assertEquals(setOf("hi"), StreamLanguages.detect(stream(title = "The.French.Connection.1971.1080p.BluRay.Hindi"), titles))
        assertEquals(setOf("fr", "hi"), StreamLanguages.detect(stream(title = "The French Connection 1971 1080p Hindi")))
        // A title that is not in the text takes nothing away.
        assertEquals(setOf("hi"), StreamLanguages.detect(stream(title = "Dune 2021 Hindi"), listOf("Dune Part Two")))
        // The language is still read when it is outside the title.
        assertEquals(setOf("fr"), StreamLanguages.detect(stream(title = "The French Connection 1971 FRENCH"), titles))
    }

    @Test
    fun `episode title is blanked too and chips follow`() {
        val titles = listOf("Money Heist", "The Spanish Prisoner")
        val streams = listOf(
            stream(title = "Money.Heist.S01E02.The.Spanish.Prisoner.1080p.Hindi"),
            stream(title = "Money Heist S01E02 The Spanish Prisoner 1080p English"),
        )
        assertEquals(listOf("en" to 1, "hi" to 1), streamLanguageOptions(streams, titles).map { it.code to it.count })
        val withTitle = streamLanguageOptions(streams).map { it.code }.toSet()
        assertTrue("es" in withTitle)
        assertFalse("es" in streamLanguageOptions(streams, titles).map { it.code })
    }

    @Test
    fun `remembered picks round trip`() {
        assertEquals("hi,ta", StreamLanguagePreference.encode(setOf("ta", "hi")))
        assertEquals(setOf("hi", "ta"), StreamLanguagePreference.decode("hi, ta,"))
        assertEquals(emptySet(), StreamLanguagePreference.decode(null))
    }
}

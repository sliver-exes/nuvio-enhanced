package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitleLanguageNormalizeTest {
    @Test
    fun castilianSpanishIsNotLatinAmerican() {
        assertEquals("es", SubtitleLanguageMatching.normalizeLanguageCode("Castellano"))
        assertEquals("es", SubtitleLanguageMatching.normalizeLanguageCode("Español (Castellano)"))
    }

    @Test
    fun latinAmericanSpanishStaysLatinAmerican() {
        assertEquals("es-419", SubtitleLanguageMatching.normalizeLanguageCode("es-LA"))
        assertEquals("es-419", SubtitleLanguageMatching.normalizeLanguageCode("Spanish (Latino)"))
        assertEquals("es-419", SubtitleLanguageMatching.normalizeLanguageCode("Español (419)"))
    }

    @Test
    fun norwegianVarietiesMatchNorwegianPreference() {
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("nob", "no"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("nb", "no"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("nno", "no"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("nn", "no"))
        assertFalse(SubtitleLanguageMatching.matchesLanguageCode("swe", "no"))
    }

    @Test
    fun chineseVarietiesMatchChinesePreference() {
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("cmn", "zh"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("yue", "zh"))
    }
}

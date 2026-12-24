package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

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
}

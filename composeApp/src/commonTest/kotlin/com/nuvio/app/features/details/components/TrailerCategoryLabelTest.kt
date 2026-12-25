package com.nuvio.app.features.details.components

import kotlin.test.Test
import kotlin.test.assertEquals

class TrailerCategoryLabelTest {
    @Test
    fun theTrailerTypeUsesTheLocalizedLabel() {
        assertEquals("Bande-annonce", trailerCategoryLabel("Trailer", "Bande-annonce"))
        assertEquals("Bande-annonce", trailerCategoryLabel(" trailer ", "Bande-annonce"))
    }

    @Test
    fun aBlankTypeUsesTheLocalizedLabel() {
        assertEquals("Bande-annonce", trailerCategoryLabel("", "Bande-annonce"))
    }

    @Test
    fun otherTypesStayAsSent() {
        assertEquals("Teaser", trailerCategoryLabel("Teaser", "Bande-annonce"))
    }
}

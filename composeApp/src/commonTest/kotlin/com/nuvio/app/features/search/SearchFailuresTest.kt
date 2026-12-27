package com.nuvio.app.features.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class SearchFailuresTest {
    @Test
    fun allCatalogsEmptyIsNoResultsNotAFailure() = runTest {
        val s = SearchFailures.summarize(listOf(NoSearchResults("a"), NoSearchResults("b")))
        assertFalse(s.allFailed)
    }

    @Test
    fun realFailureNextToAnEmptyCatalogIsStillReported() = runTest {
        val s = SearchFailures.summarize(listOf(NoSearchResults("a"), IllegalStateException("boom")))
        assertTrue(s.allFailed)
        assertEquals("boom", s.firstMessage)
    }

    @Test
    fun anyCatalogWithItemsMeansNotFailed() = runTest {
        assertFalse(SearchFailures.summarize(listOf(null, IllegalStateException("x"))).allFailed)
    }

    @Test
    fun onlyRealFailuresIsFailed() = runTest {
        assertTrue(SearchFailures.summarize(listOf(IllegalStateException("x"))).allFailed)
    }
}

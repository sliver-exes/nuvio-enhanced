package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadSelectionTest {
    @Test
    fun startSelectsTheLongPressedRow() {
        val selection = DownloadSelection().start("a")
        assertTrue(selection.active)
        assertEquals(setOf("a"), selection.ids)
    }

    @Test
    fun toggleAddsAndRemoves() {
        val selection = DownloadSelection().start("a").toggle("b").toggle("a")
        assertEquals(setOf("b"), selection.ids)
        assertTrue(selection.active)
    }

    @Test
    fun seasonToggleSelectsThenClearsOnlyThatSeason() {
        val season1 = listOf("s1e1", "s1e2")
        val season2 = listOf("s2e1")
        val selected = DownloadSelection().start("s2e1").toggleGroup(season1)
        assertEquals(setOf("s1e1", "s1e2", "s2e1"), selected.ids)
        assertEquals(setOf("s2e1"), selected.toggleGroup(season1).ids)
    }

    @Test
    fun partialSeasonToggleSelectsTheRest() {
        val season = listOf("e1", "e2", "e3")
        val selected = DownloadSelection().start("e1").toggleGroup(season)
        assertTrue(selected.isAllSelected(season))
    }

    @Test
    fun selectAllThenDeselectAll() {
        val all = listOf("a", "b", "c")
        val selected = DownloadSelection().start("a").toggleAll(all)
        assertEquals(all.toSet(), selected.ids)
        val cleared = selected.toggleAll(all)
        assertTrue(cleared.ids.isEmpty())
        assertTrue(cleared.active)
    }

    @Test
    fun retainDropsMissingIdsAndExitsWhenListIsEmpty() {
        val selection = DownloadSelection().start("a").toggle("b")
        assertEquals(setOf("a"), selection.retain(listOf("a", "c")).ids)
        assertFalse(selection.retain(emptyList()).active)
    }

    @Test
    fun emptyGroupIsNeverAllSelected() {
        assertFalse(DownloadSelection().isAllSelected(emptyList()))
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class TrackSelectionSnapshotTest {
    private fun audio(id: String, label: String, language: String, channels: Int = 2) =
        TrackDescriptor(id, language, label, "audio/mp4a-latm", null, channels, 0)

    @Test
    fun idMatchWinsWhenItIsUnique() {
        val chosen = TrackSelectionSnapshot.of(1, 0, audio("2", "Dub", "ja"))
        val rebuilt = listOf(audio("1", "Dub", "ja"), audio("2", "Dub", "ja"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun renumberedIdsFallBackToAUniqueLabel() {
        val chosen = TrackSelectionSnapshot.of(1, 1, audio("2", "Commentary", "en"))
        val rebuilt = listOf(audio("0:1", "Main", "en"), audio("0:2", "Commentary", "en"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun twoTracksWithTheSameNameKeepTheirPosition() {
        val chosen = TrackSelectionSnapshot.of(1, 1, audio("b", "Japanese", "ja"))
        val rebuilt = listOf(audio("0:a", "Japanese", "ja"), audio("0:b", "Japanese", "ja"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun twoTracksWithTheSameNameAreToldApartByTheirFormat() {
        val chosen = TrackSelectionSnapshot.of(1, 0, audio("a", "Japanese", "ja", channels = 6))
        val rebuilt = listOf(audio("0:x", "Japanese", "ja", channels = 2), audio("0:y", "Japanese", "ja", channels = 6))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun oldPositionBeyondTheRebuiltTracksGivesNone() {
        val chosen = TrackSelectionSnapshot.of(1, 5, audio("x", "Gone", "xx"))
        assertEquals(-1, chosen.restoreIndex(listOf(audio("1", "A", "en"))))
        assertEquals(-1, chosen.restoreIndex(emptyList()))
    }

    @Test
    fun nothingMatchesKeepsTheOldPosition() {
        val chosen = TrackSelectionSnapshot.of(1, 2, audio("x", "Gone", "xx"))
        assertEquals(2, chosen.restoreIndex(listOf(audio("1", "A", "en"), audio("2", "B", "fr"))))
    }
}

package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackSelectionSnapshotTest {
    private fun audio(id: String, label: String, language: String, channels: Int = 2) =
        Format.Builder()
            .setId(id)
            .setLabel(label)
            .setLanguage(language)
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(channels)
            .build()

    @Test
    fun idMatchWinsWhenItIsUnique() {
        val chosen = TrackSelectionSnapshot.of(C.TRACK_TYPE_AUDIO, 0, audio("2", "Dub", "ja"))
        val rebuilt = listOf(audio("1", "Dub", "ja"), audio("2", "Dub", "ja"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun renumberedIdsFallBackToAUniqueLabel() {
        val chosen = TrackSelectionSnapshot.of(C.TRACK_TYPE_AUDIO, 1, audio("2", "Commentary", "en"))
        val rebuilt = listOf(audio("0:1", "Main", "en"), audio("0:2", "Commentary", "en"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun twoTracksWithTheSameNameKeepTheirPosition() {
        val chosen = TrackSelectionSnapshot.of(C.TRACK_TYPE_AUDIO, 1, audio("b", "Japanese", "ja"))
        val rebuilt = listOf(audio("0:a", "Japanese", "ja"), audio("0:b", "Japanese", "ja"))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun twoTracksWithTheSameNameAreToldApartByTheirFormat() {
        val chosen = TrackSelectionSnapshot.of(C.TRACK_TYPE_AUDIO, 0, audio("a", "Japanese", "ja", channels = 6))
        val rebuilt = listOf(audio("0:x", "Japanese", "ja", channels = 2), audio("0:y", "Japanese", "ja", channels = 6))
        assertEquals(1, chosen.restoreIndex(rebuilt))
    }

    @Test
    fun nothingMatchesKeepsTheOldPosition() {
        val chosen = TrackSelectionSnapshot.of(C.TRACK_TYPE_AUDIO, 2, audio("x", "Gone", "xx"))
        assertEquals(2, chosen.restoreIndex(listOf(audio("1", "A", "en"), audio("2", "B", "fr"))))
    }
}

package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RcloneCloudMatchTest {
    private fun id(name: String) = RcloneCloudMatch.idInName(name)

    @Test
    fun taggedAndBareIdsAreRead() {
        assertEquals("imdb" to "tt0133093", id("Movie {imdb-tt0133093}")!!.let { it.source to it.value })
        assertEquals("imdb" to "tt0133093", id("Movie [imdbid-tt0133093]")!!.let { it.source to it.value })
        assertEquals("tmdb" to "603", id("The Matrix (1999) [tmdbid-603]")!!.let { it.source to it.value })
        assertEquals("tmdb" to "1399", id("Show {tmdb-1399}")!!.let { it.source to it.value })
        assertEquals("anidb" to "21", id("One Piece [anidb-21]")!!.let { it.source to it.value })
        assertEquals("imdb" to "tt0133093", id("Film tt0133093 1080p")!!.let { it.source to it.value })
    }

    @Test
    fun namesWithoutAnIdGiveNull() {
        assertNull(id("Heat (1995)"))
        assertNull(id("[tmdbid-abc]"))
        assertNull(id("tt123"))
        assertNull(id("xtt0133093"))
        assertNull(id("Movie {imdb-nm0000093}"))
    }

    @Test
    fun theCardNamesItsOwnFileThenItsFolder() {
        val hits = listOf(RcloneLiveLogic.hitFor("r", "Movie {imdb-tt0133093}/Movie.mkv", 1))
        val card = RcloneCloudLibrary.build(hits, emptyList(), listOf("r"), RcloneBrowseState()).single()
        assertEquals("tt0133093", assertNotNull(RcloneCloudMatch.idOfCard(card)).value)
        val plain = RcloneCloudLibrary.build(listOf(RcloneLiveLogic.hitFor("r", "Heat (1995).mkv", 1)), emptyList(), listOf("r"), RcloneBrowseState()).single()
        assertNull(RcloneCloudMatch.idOfCard(plain))
    }
}

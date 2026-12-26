package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RclonePathsTest {
    @Test
    fun pathsJoinSplitAndCrumb() {
        assertEquals("a", RclonePaths.join("", "a"))
        assertEquals("a/b", RclonePaths.join("a", "b"))
        assertEquals("a", RclonePaths.parent("a/b"))
        assertEquals("", RclonePaths.parent("a"))
        assertEquals("b", RclonePaths.name("a/b"))
        assertEquals(listOf("a" to "a", "b" to "a/b", "c" to "a/b/c"), RclonePaths.crumbs("a/b/c"))
        assertEquals(emptyList(), RclonePaths.crumbs(""))
    }

    @Test
    fun urlPathsArePercentEncodedAsUtf8() {
        assertEquals("Movies/The%20Film%20%282024%29.mkv", RclonePaths.encodeUrlPath("Movies/The Film (2024).mkv"))
        assertEquals("a%23b%3Fc%25d", RclonePaths.encodeUrlPath("a#b?c%d"))
        assertEquals("%C3%A9%E6%97%A5", RclonePaths.encodeUrlPath("é日"))
        assertEquals("keep-._~/ok", RclonePaths.encodeUrlPath("keep-._~/ok"))
        assertEquals("http://127.0.0.1:5/a%20b/c.mkv", RclonePaths.fileUrl("http://127.0.0.1:5/", "a b/c.mkv"))
    }

    @Test
    fun basicAuthIsBase64OfUserAndPassword() {
        assertEquals(mapOf("Authorization" to "Basic dTpw"), RclonePaths.basicAuthHeader("u", "p"))
    }

    @Test
    fun videoIdsRoundTrip() {
        val id = RclonePaths.videoId("my box", "Movies/A: B.mkv")
        assertEquals("cloud:rclone:my box:Movies/A: B.mkv", id)
        assertEquals("my box" to "Movies/A: B.mkv", RclonePaths.parseVideoId(id))
        assertNull(RclonePaths.parseVideoId("cloud:torbox:1:2"))
        assertNull(RclonePaths.parseVideoId("tt1234:1:1"))
        assertNull(RclonePaths.parseVideoId("cloud:rclone:box:"))
        assertNull(RclonePaths.parseVideoId("cloud:rclone::x"))
    }
}

class RcloneSubtitlesTest {
    private val folder = listOf(
        "Movie.srt", "Movie.en.srt", "Movie.pt-BR.ass", "Movie.eng.forced.srt", "movie.fr.vtt",
        "Movie 2.srt", "Other.srt", "Movie.2024.srt", "Movie.commentary track.srt",
    )

    @Test
    fun sameNameFilesAreMatchedWithTheirLanguage() {
        assertEquals(
            listOf(
                "Movie.srt" to "und",
                "Movie.en.srt" to "en",
                "Movie.pt-BR.ass" to "pt-BR",
                "Movie.eng.forced.srt" to "eng",
                "movie.fr.vtt" to "fr",
                "Movie.2024.srt" to "und",
                "Movie.commentary track.srt" to "und",
            ),
            RcloneSubtitles.matching("Movie.mkv", folder),
        )
    }

    @Test
    fun aDifferentBaseNameIsNotMatched() {
        assertEquals(listOf("Movie 2.srt" to "und"), RcloneSubtitles.matching("Movie 2.mp4", folder))
        assertEquals(emptyList(), RcloneSubtitles.matching("Nothing.mkv", folder))
    }

    @Test
    fun languageSuffixesAreOnlyTakenWhenTheyLookLikeLanguages() {
        assertEquals("en", RcloneSubtitles.languageFrom("en"))
        assertEquals("pt-BR", RcloneSubtitles.languageFrom("pt-BR"))
        assertEquals("und", RcloneSubtitles.languageFrom("2024"))
        assertEquals("und", RcloneSubtitles.languageFrom("x"))
        assertEquals("und", RcloneSubtitles.languageFrom(""))
    }
}

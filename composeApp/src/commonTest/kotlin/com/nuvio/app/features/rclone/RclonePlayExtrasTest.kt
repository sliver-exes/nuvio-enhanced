package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.player.ExternalPlayerPlaybackRequest
import com.nuvio.app.features.player.SubtitleInput
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val sameCode: (String?, String) -> Boolean = { a, b -> a.orEmpty().lowercase() == b.lowercase() }

class RcloneSmartSubtitlesTest {
    private fun tags(video: String, vararg files: String) =
        RcloneSmartSubtitles.tag(video, RcloneSubtitles.matching(video, files.toList()))

    @Test
    fun flagsAreReadFromTheSuffix() {
        val t = tags("Movie.mkv", "Movie.en.srt", "Movie.en.forced.srt", "Movie.en.sdh.srt", "Movie.forced.hi.srt")
        assertEquals(
            listOf(SidecarFlavor.Full, SidecarFlavor.Forced, SidecarFlavor.Sdh, SidecarFlavor.Forced),
            t.map { it.flavor },
        )
        // A flag in front of the language no longer hides the language.
        assertEquals(listOf("en", "en", "en", "hi"), t.map { it.language })
    }

    @Test
    fun languageReaderSkipsFlagWords() {
        assertEquals("en", RcloneSubtitles.languageFrom("forced.en"))
        assertEquals("eng", RcloneSubtitles.languageFrom("eng.forced"))
        assertEquals("und", RcloneSubtitles.languageFrom("forced"))
        assertEquals("und", RcloneSubtitles.languageFrom(""))
    }

    @Test
    fun preferredLanguageComesFirstAndFullBeatsForcedAndSdh() {
        val t = tags("M.mkv", "M.hi.srt", "M.en.forced.srt", "M.en.sdh.srt", "M.en.srt")
        val ordered = RcloneSmartSubtitles.order(t, listOf("en"), false, null, sameCode)
        assertEquals(listOf("M.en.srt", "M.en.sdh.srt", "M.en.forced.srt", "M.hi.srt"), ordered.map { it.file })
    }

    @Test
    fun secondLanguageIsUsedWhenTheFirstIsMissing() {
        val t = tags("M.mkv", "M.fr.srt", "M.hi.srt")
        val ordered = RcloneSmartSubtitles.order(t, listOf("en", "hi"), false, null, sameCode)
        assertEquals("M.hi.srt", ordered.first().file)
    }

    @Test
    fun forcedPreferenceFlipsTheFlavorOrder() {
        val t = tags("M.mkv", "M.en.srt", "M.en.forced.srt")
        val ordered = RcloneSmartSubtitles.order(t, emptyList(), true, null, sameCode)
        assertEquals("M.en.forced.srt", ordered.first().file)
    }

    @Test
    fun rememberedPickBeatsThePreference() {
        val t = tags("M.mkv", "M.en.srt", "M.hi.srt")
        val ordered = RcloneSmartSubtitles.order(t, listOf("en"), false, RememberedSidecar("hi", SidecarFlavor.Full), sameCode)
        assertEquals("M.hi.srt", ordered.first().file)
        // The memory is for a language and flavor: forced hindi lines do not stand in for full hindi.
        val forcedOnly = tags("M.mkv", "M.en.srt", "M.hi.forced.srt")
        val again = RcloneSmartSubtitles.order(forcedOnly, listOf("en"), false, RememberedSidecar("hi", SidecarFlavor.Full), sameCode)
        assertEquals("M.en.srt", again.first().file)
    }

    @Test
    fun withNothingToGoByTheFolderOrderStays() {
        val t = tags("M.mkv", "M.b.srt", "M.a.srt", "M.srt")
        assertEquals(t.map { it.file }, RcloneSmartSubtitles.order(t, emptyList(), false, null, sameCode).map { it.file })
    }

    @Test
    fun seriesKeyIsTheTitleOfAnEpisodeOnly() {
        val a = RcloneSmartSubtitles.seriesKey("Some.Show.S01E02.1080p.WEB-DL.mkv")
        val b = RcloneSmartSubtitles.seriesKey("Some.Show.S03E10.720p.mkv")
        assertEquals(a, b)
        assertTrue(!a.isNullOrBlank())
        assertNull(RcloneSmartSubtitles.seriesKey("Some.Movie.2019.1080p.mkv"))
    }

    @Test
    fun choicesKeepTheNewestAndSurviveTheRoundTrip() {
        val choices = RcloneSubtitleChoices(cap = 2)
        choices.put("a", RememberedSidecar("en", SidecarFlavor.Full))
        choices.put("b", RememberedSidecar("hi", SidecarFlavor.Sdh))
        choices.put("a", RememberedSidecar("fr", SidecarFlavor.Forced))
        choices.put("c", RememberedSidecar("de", SidecarFlavor.Full))
        assertNull(choices.get("b"))
        assertEquals(2, choices.size)
        val json = Json.encodeToString(StoredChoices.serializer(), choices.toStored())
        val back = RcloneSubtitleChoices.fromStored(Json.decodeFromString(StoredChoices.serializer(), json))
        assertEquals(RememberedSidecar("fr", SidecarFlavor.Forced), back.get("a"))
        assertEquals(RememberedSidecar("de", SidecarFlavor.Full), back.get("c"))
    }
}

class RcloneOfflineTest {
    private fun download(videoId: String, parent: String, status: DownloadStatus, uri: String? = "file:///x.mkv") = DownloadItem(
        id = "d", contentType = "movie", parentMetaId = parent, parentMetaType = "movie", videoId = videoId,
        title = "t", streamTitle = "s", providerName = "rclone", sourceUrl = "http://127.0.0.1:1/x",
        localFileUri = uri, fileName = "x.mkv", status = status, createdAtEpochMs = 0, updatedAtEpochMs = 0,
    )

    @Test
    fun onlineNeverMarksAFile() {
        assertEquals(OfflineMark.Normal, RcloneOffline.mark(offline = false, hasLocalCopy = false))
        assertEquals(OfflineMark.Normal, RcloneOffline.mark(offline = false, hasLocalCopy = true))
    }

    @Test
    fun offlineDimsOnlyFilesWithoutALocalCopy() {
        assertEquals(OfflineMark.Unavailable, RcloneOffline.mark(offline = true, hasLocalCopy = false))
        assertEquals(OfflineMark.LocalCopy, RcloneOffline.mark(offline = true, hasLocalCopy = true))
    }

    @Test
    fun aFinishedDownloadIsFoundByVideoIdOrEncodedId() {
        val byVideo = download(RclonePaths.videoId("r", "a/b.mkv"), "other", DownloadStatus.Completed)
        val byRef = download("x", RcloneItemRef("r", "a/b.mkv").encode(), DownloadStatus.Completed)
        assertTrue(RcloneOffline.hasLocalCopy(listOf(byVideo), "r", "a/b.mkv"))
        assertTrue(RcloneOffline.hasLocalCopy(listOf(byRef), "r", "a/b.mkv"))
        assertFalse(RcloneOffline.hasLocalCopy(listOf(byVideo), "r", "a/c.mkv"))
    }

    @Test
    fun anUnfinishedOrFilelessDownloadIsNotACopy() {
        val id = RclonePaths.videoId("r", "a.mkv")
        assertFalse(RcloneOffline.hasLocalCopy(listOf(download(id, "p", DownloadStatus.Downloading)), "r", "a.mkv"))
        assertFalse(RcloneOffline.hasLocalCopy(listOf(download(id, "p", DownloadStatus.Completed, uri = null)), "r", "a.mkv"))
    }
}

class RcloneExternalTest {
    private val auth = RclonePaths.basicAuthHeader("nab12", "ff00")

    @Test
    fun credentialsComeBackFromTheHeader() {
        assertEquals("nab12" to "ff00", RcloneExternal.credentialsFrom(auth))
        assertEquals("nab12" to "ff00", RcloneExternal.credentialsFrom(mapOf("authorization" to auth.getValue("Authorization"))))
        assertNull(RcloneExternal.credentialsFrom(emptyMap()))
        assertNull(RcloneExternal.credentialsFrom(mapOf("Authorization" to "Bearer abc")))
    }

    @Test
    fun userInfoGoesOnlyIntoTheLocalServeAddress() {
        assertEquals("http://nab12:ff00@127.0.0.1:41873/a%20b.mkv", RcloneExternal.withUserInfo("http://127.0.0.1:41873/a%20b.mkv", "nab12", "ff00"))
        assertEquals("https://example.com/a.mkv", RcloneExternal.withUserInfo("https://example.com/a.mkv", "u", "p"))
    }

    @Test
    fun aCloudRequestGetsCredentialsOnTheFileAndItsSubtitles() {
        val request = ExternalPlayerPlaybackRequest(
            sourceUrl = "http://127.0.0.1:9/m.mkv",
            title = "m",
            sourceHeaders = auth,
            subtitles = listOf(SubtitleInput("http://127.0.0.1:9/m.en.srt", "m.en.srt", "en")),
        )
        val out = RcloneExternal.prepare(request)
        assertEquals("http://nab12:ff00@127.0.0.1:9/m.mkv", out.sourceUrl)
        assertEquals("http://nab12:ff00@127.0.0.1:9/m.en.srt", out.subtitles?.single()?.url)
        assertEquals(auth, out.sourceHeaders)
    }

    @Test
    fun otherRequestsAreUntouched() {
        val plain = ExternalPlayerPlaybackRequest(sourceUrl = "https://cdn.example/m.mkv", title = "m", sourceHeaders = auth)
        assertEquals(plain, RcloneExternal.prepare(plain))
        val noAuth = ExternalPlayerPlaybackRequest(sourceUrl = "http://127.0.0.1:9/m.mkv", title = "m")
        assertEquals(noAuth, RcloneExternal.prepare(noAuth))
    }
}
